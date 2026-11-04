package com.smartrecruit.resume.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.resume.dto.ParseStatusResponse;
import com.smartrecruit.resume.dto.ResumeManualRequest;
import com.smartrecruit.resume.entity.Resume;
import com.smartrecruit.resume.service.ResumeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@RestController
@RequestMapping("/api/resume")
@RequiredArgsConstructor
public class ResumeController {

    private final ResumeService resumeService;

    /**
     * 上传简历（T68/§B-1）。
     *
     * <p><b>改前的状态（已实测复现）</b>：本方法<b>读了 Authorization 但从没判过它</b> ——
     * {@code userId} 为 null 时照样往下走，最终在 {@code INSERT INTO resume} 被
     * DB 的 NOT NULL 约束拦下，回给匿名调用方的是 {@code code=500} + <b>原始 SQL 文本</b>。
     * 也就是说：拦下匿名上传的<b>不是鉴权，而是一次数据库报错</b>。
     *
     * <p><b>改法（两道防线）</b>：
     * <ol>
     *   <li>本层：{@code userId == null} 直接回 401（业务码，与项目既有口径一致），
     *       <b>不给 service 任何拿 null userId 去 insert 的机会</b>；</li>
     *   <li>service 层：{@code ResumeServiceImpl#uploadResume} 再断言一次 ——
     *       将来若有别的调用方（新端点、内部调用、测试）绕过本层直接进 service，
     *       那一层同样拒绝，不会静默写出 user_id 为空的脏行。</li>
     * </ol>
     * 另有第三道来自 {@code LoginRequiredAuthFilter}（本单新增）：匿名请求在
     * <b>过滤器阶段</b>就被真 HTTP 401 拦下，根本到不了 Controller。
     *
     * <p><b>会不会打断已登录路径</b>：不会。前端 {@code ResumeUpload.vue} 走
     * {@code request.js} 统一带 {@code Authorization}，正常上传的 userId 非空。
     */
    @PostMapping("/upload")
    public Result<Map<String, Long>> uploadResume(@RequestParam("file") MultipartFile file, HttpServletRequest request) {
        Long userId = TokenAuth.userId(request.getHeader(JwtUtils.HEADER_NAME));
        if (userId == null) {
            // 刻意 return 而不 throw：抛 RuntimeException 会被 GlobalExceptionHandler
            // 接成 code=500，而"没登录"必须是 401 —— 口径错了比没加校验更糟，
            // 调用方会照着 500 去查服务端日志，方向从一开始就是错的。
            log.warn("未登录用户尝试上传简历，已拒绝（未写库、未落盘）");
            return unauthorized();
        }
        Long resumeId = resumeService.uploadResume(userId, file);

        Map<String, Long> result = new HashMap<>();
        result.put("resumeId", resumeId);
        return Result.success(result);
    }

    /**
     * 触发（重新）解析一份简历。
     *
     * <p>对应前端 {@code api/resume.js} 里的 parseResume(id) —— 这是 P0 第 9 个
     * "前端定义了、后端不存在"的接口：解析服务 {@code ResumeParseService}
     * 和状态查询 {@code /status/{resumeId}} 早就有了，唯独缺这个触发入口。
     *
     * <p>立刻返回、解析在 {@code @Async} 线程池里跑：一次解析要调 DeepSeek，
     * 十几秒起步，同步跑会让浏览器直接超时。前端拿到 200 后轮询
     * {@code /status/{resumeId}} 看进度即可。
     *
     * <p>必须校验归属：不校验的话，任何人拿一个自增的 resumeId 就能触发
     * 别人的简历解析，白白消耗平台的 AI 额度。
     *
     * <p><b>T79/F3' 之后这里多了两道检查</b>（频控 + 文件体积）：
     * 一次解析 = 一次<b>真实付费</b>的 DeepSeek 调用，所以"能不能反复点"这件事
     * 不能只靠前端按钮 disable —— curl 一圈就把额度烧掉了。
     *
     * <p>这里的检查是为了<b>立刻告诉用户原因</b>；真正扣配额、真正拦下万一分之一的
     * 竞态，靠的是 {@code ResumeServiceImpl.parseResumeAsync} 里的那道闸门
     * （它还被"上传后自动解析"复用，所以这条URL绕不开）。
     *
     * <p>⚠️ <b>口径</b>：被频控拦下回的是 <b>HTTP 200 + body.code=429</b>，
     * 与 T78 投稿、T79/F6 注册保持一致，<b>不是</b>真实 HTTP 429。
     */
    @PostMapping("/{resumeId}/parse")
    public Result<Void> parseResume(@PathVariable Long resumeId, HttpServletRequest request) {
        Long userId = extractUserId(request);

        Resume resume = resumeService.getResumeById(resumeId);
        if (resume == null) {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }
        if (!Objects.equals(resume.getUserId(), userId)) {
            throw new RuntimeException(ResultCode.FORBIDDEN.getMessage());
        }

        // ── 闸门一 · 频控（只在两者都为辅）──────────────────────────────
        if (!resumeService.hasParseQuota(userId)) {
            log.warn("解析被频控拦下：resumeId={}, userId={}", resumeId, userId);
            return Result.error(ResultCode.TOO_MANY_REQUESTS.getCode(),
                    "解析过于频繁：每 10 分钟最多 " + ResumeService.PARSE_MAX_IN_WINDOW
                            + " 次，请稍后再试");
        }

        // ── 闸门二 · 文件体积（>20MB 拒解析，但上传记录保留）────────────
        // 量的是磁盘上**已存的**文件，不是上传那一刻的 multipart size ——
        // 这样那些"过去传进来的超大文件"重解析时也会一并被拦下。
        String tooLarge = tooLargeReason(resume);
        if (tooLarge != null) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), tooLarge);
        }

        if (!resumeService.parseResumeAsync(resumeId, userId)) {
            // 竞态兜底：理论上过不了预检查，真过不了说明刚才被别的请求用掉了配额。
            // 文案里写"稍后"而不是"禁止"，因为这不是业务拒绝。
            return Result.error(ResultCode.TOO_MANY_REQUESTS.getCode(),
                    "解析过于频繁：刚刚已提交了解析任务，请稍后再试");
        }

        log.info("已提交简历解析任务：resumeId={}, userId={}", resumeId, userId);
        return Result.success();
    }

    /**
     * 文件是否超过单次解析上限（对磁盘上已存的文件判断）。
     *
     * <p>和 Service 层那道是同一个阈值 {@link ResumeService#MAX_PARSE_BYTES}，
     * 这里只是提前问一次，好让用户立刻看到原因而不是等异步轮询。
     */
    private String tooLargeReason(Resume resume) {
        if (resume.getFileUrl() == null || resume.getFileUrl().isBlank()) {
            return null;
        }
        try {
            long bytes = Files.size(Paths.get(resume.getFileUrl()));
            if (bytes > ResumeService.MAX_PARSE_BYTES) {
                return String.format(
                        "文件过大（%.1f MB），超过单次解析上限 %d MB，已跳过解析。请压缩后重新上传。",
                        bytes / 1024.0 / 1024.0, ResumeService.MAX_PARSE_BYTES / 1024 / 1024);
            }
        } catch (IOException e) {
            log.warn("读取简历文件大小失败：resumeId={}, err={}", resume.getId(), e.getMessage());
            return "无法读取简历文件，已跳过解析";
        }
        return null;
    }

    /** 从 Authorization 头解析当前登录用户 ID，取不到就抛 401。 */
    private Long extractUserId(HttpServletRequest request) {
        String token = request.getHeader(JwtUtils.HEADER_NAME);
        if (token != null && token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        Long userId = JwtUtils.getUserId(token);
        if (userId == null) {
            throw new RuntimeException(ResultCode.UNAUTHORIZED.getMessage());
        }
        return userId;
    }

    /**
     * 解析状态 / 错误信息（T54/C-3）。
     *
     * <p><b>改前的状态</b>：不读 Authorization，任何人拼一个自增 resumeId
     * 就能轮询出别人的解析状态与失败原因。虽然不含姓名手机，但"哪一份简历解析失败了、
     * 为什么失败"本身也是别人的数据。
     *
     * <p><b>改法</b>：与 T51 给 {@code GET /api/resume/{id}} 加的那条保持一致 ——
     * 无 token → 401；既不是本人也不是管理员 → 403。
     *
     * <p><b>会不会打断演示</b>：不会。全仓搜过，前端<b>没有任何页面</b>调这个端点
     * （{@code ResumeUpload.vue} 读的是简历列表里的 {@code parseStatus} 字段，不轮询这里），
     * 也没有 Feign 调用方。它是"接口在、但当前没人用"的状态。
     */
    @GetMapping("/status/{resumeId}")
    public Result<ParseStatusResponse> getParseStatus(@PathVariable Long resumeId,
                                                      HttpServletRequest request) {
        Long userId = currentUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Resume resume = resumeService.getResumeById(resumeId);
        if (resume == null) {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }
        if (!Objects.equals(resume.getUserId(), userId) && !isAdmin(request)) {
            log.warn("越权查询解析状态被拒绝：resumeId={}, ownerUserId={}, 请求方 userId={}",
                    resumeId, resume.getUserId(), userId);
            return forbidden();
        }
        return Result.success(resumeService.getParseStatus(resumeId));
    }

    /**
     * 按 ID 取单份简历。match-service 的 ResumeFeignClient 走的就是这个 GET。
     *
     * <p>注意顺序无关：Spring 按「路径 + method」匹配，这里补上 GET 之后，
     * 下面的 @DeleteMapping("/{resumeId}") 不再吞掉 GET 请求（原先会 405）。
     *
     * <p><b>T51/E3 归属校验</b>：原来这个 GET 不读 Authorization，
     * 任何人拼一个自增 resumeId 就能读到别人的姓名 / 邮箱 / 手机号（IDOR）。
     * 现在要求：无 token → 401；不是本人也不是管理员 → 403。
     *
     * <p><b>内部调用怎么办</b>：match-service 的 Feign 原来不带 token，加了校验后会全部 401，
     * 推荐 / 匹配解读 / 推荐详情三条演示链路会一起断。所以在 match-service 侧加了
     * {@code FeignAuthPropagationInterceptor}，把当前请求的 Authorization 原样透传过来。
     * 效果是"match-service 只能读到<b>调用者本人</b>的简历"，权限并没有被放宽，
     * 只是内部调用不再被误判成匿名访问。
     */
    @GetMapping("/{resumeId}")
    public Result<Resume> getResumeById(@PathVariable Long resumeId, HttpServletRequest request) {
        // 这里刻意<b>不抛异常</b>，而是直接返回带 401/403 业务码的 Result：
        // 抛 RuntimeException 会被 GlobalExceptionHandler 的 handleRuntimeException 接住，
        // 返回的是 code=500（"未授权，请先登录"这几个字配着 500，等于没告诉调用方该怎么处理）。
        Long userId = currentUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Resume resume = resumeService.getResumeById(resumeId);
        if (resume == null) {
            // T171：文案不变（"简历不存在"），只是从"裸 RuntimeException → 码 500"
            // 改成"带码 700"，对外 HTTP 404（改前是 500）。
            // ⚠️ 这个端点正是 match-service 的 ResumeFeignClient 调的那个 GET：
            // 那边带 X-SR-Feign-Call: 1，所以它收到的仍是 HTTP 200 + code 700，
            // Feign 不会抛 ErrorDecoder，resumeDenial 的 ④ 分支照旧能读到这句文案。
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }
        // 管理员（role=1）可读全部：管理端要看任意一份简历，走的是"带管理员 token"的路径。
        if (!Objects.equals(resume.getUserId(), userId) && !isAdmin(request)) {
            log.warn("越权读取简历被拒绝：resumeId={}, ownerUserId={}, 请求方 userId={}",
                    resumeId, resume.getUserId(), userId);
            return forbidden();
        }
        return Result.success(resume);
    }

    /**
     * 以下 401/403/取 userId/取 role 的判定，T56 起统一转调
     * {@link TokenAuth} —— 本项目里这套「读 Authorization → 判身份」的逻辑<b>只有那一份实现</b>，
     * 本类不再自己拼一遍 {@code "Bearer "} 前缀和 role 字符串比较。
     * 保留这几个私有方法只是为了不改动本类既有调用点的签名，方法体已是纯转调。
     */
    private <T> Result<T> unauthorized() {
        return TokenAuth.unauthorized();
    }

    /** 身份不对：业务码 403。 */
    private <T> Result<T> forbidden() {
        return TokenAuth.forbidden();
    }

    /** 从 Authorization 头解析 userId，取不到返回 null（不抛异常）。 */
    private Long currentUserId(HttpServletRequest request) {
        return TokenAuth.userId(request.getHeader(JwtUtils.HEADER_NAME));
    }

    /** token 里的 role 是否为管理员（"1"）。 */
    private boolean isAdmin(HttpServletRequest request) {
        return TokenAuth.isAdmin(request.getHeader(JwtUtils.HEADER_NAME));
    }

    @GetMapping("/list")
    public Result<List<Resume>> getResumeList(HttpServletRequest request) {
        Long userId = TokenAuth.userId(request.getHeader(JwtUtils.HEADER_NAME));
        List<Resume> resumes = resumeService.getResumeList(userId);
        return Result.success(resumes);
    }

    /**
     * 手工填写 / 修改简历基础信息（T105）。
     *
     * <p><b>存在的唯一理由</b>：T105 把"传了非简历文件"明确拦下来之后，
     * 提示框必须给出两条出路 ——「重新上传」和「手动填写」。而改前项目里
     * <b>没有任何不通过文件创建/补全简历的入口</b>（前端 {@code api/resume.js}
     * 里那个 {@code updateResume} 在后端从来就不存在，是死接口）。
     * 不补这个端点，"手动填写"就是一颗点了没反应的按钮 —— 比没有更糟。
     *
     * <p><b>安全口径与 {@code GET /{resumeId}} / {@code DELETE /{resumeId}} 完全一致</b>：
     * 无 token → 401；简历不存在 → 404；既不是本人也不是管理员 → 403。
     * 新增的写接口尤其不能松 —— 这是本轮唯一能改到他人简历内容的入口。
     */
    @PutMapping("/{resumeId}")
    public Result<Resume> updateResume(@PathVariable Long resumeId,
                                       @RequestBody ResumeManualRequest body,
                                       HttpServletRequest request) {
        Long userId = currentUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Resume resume = resumeService.getResumeById(resumeId);
        if (resume == null) {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }
        if (!Objects.equals(resume.getUserId(), userId) && !isAdmin(request)) {
            log.warn("越权修改简历被拒绝：resumeId={}, ownerUserId={}, 请求方 userId={}",
                    resumeId, resume.getUserId(), userId);
            return forbidden();
        }
        if (body == null || body.getFullName() == null || body.getFullName().isBlank()) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "姓名不能为空");
        }
        return Result.success(resumeService.updateBasicInfo(resumeId,
                body.getFullName(), body.getPhone(), body.getEmail(),
                body.getExpectedCity(), body.getSummary()));
    }

    /**
     * 删除一份简历（T56/#1）。
     *
     * <p><b>改前的状态</b>：方法签名里连 {@code HttpServletRequest} 都没有，
     * 即完全不读 Authorization。任何人拼一个自增 resumeId 发一个 DELETE，
     * 就能把<b>别人的简历删掉</b> —— 这是本批 6 条里唯一能直接销毁用户数据的，
     * 比 T54 那个"能读"的 GET 更重。
     *
     * <p><b>改法</b>：与 T51 给 {@code GET /api/resume/{resumeId}} 加的口径完全一致 ——
     * 无 token → 401；既不是本人也不是管理员 → 403；简历不存在 → 404（沿用 RESUME_NOT_FOUND）。
     * 先查出简历、判归属，通过后才真正删。
     *
     * <p><b>会不会打断演示</b>：不会。唯一使用方是求职者端 {@code ResumeUpload.vue:227}
     * 的"删除"按钮，删的是自己列表里的简历；前端 {@code api/request.js} 拦截器统一带
     * {@code Authorization: Bearer <token>}，所以"本人删本人"这一路径原样通过。
     * 全仓无内部 Feign 调用此端点。
     */
    @DeleteMapping("/{resumeId}")
    public Result<Void> deleteResume(@PathVariable Long resumeId, HttpServletRequest request) {
        Long userId = currentUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Resume resume = resumeService.getResumeById(resumeId);
        if (resume == null) {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }
        if (!Objects.equals(resume.getUserId(), userId) && !isAdmin(request)) {
            log.warn("越权删除简历被拒绝：resumeId={}, ownerUserId={}, 请求方 userId={}",
                    resumeId, resume.getUserId(), userId);
            return forbidden();
        }
        resumeService.deleteResume(resumeId);
        log.info("简历已删除：resumeId={}, 操作方 userId={}", resumeId, userId);
        return Result.success();
    }

    // ==================== 管理端 ====================

    /**
     * 全部用户的简历（管理端列表用，不按 userId 过滤）。
     *
     * <p><b>T51/E3</b>：这是全站泄露面最大的一个 GET —— 它一次返回<b>全部</b>简历，
     * 每份都带姓名 / 邮箱 / 手机号，而且原来不需要任何身份。现在要求 role=1。
     * admin-service 的 Feign 已通过 {@code FeignAuthPropagationInterceptor}
     * 透传管理员 token，所以管理端页面照常。
     */
    @GetMapping("/admin/list")
    public Result<List<Resume>> adminList(HttpServletRequest request) {
        Long userId = currentUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        if (!isAdmin(request)) {
            log.warn("非管理员尝试拉取全部简历：userId={}", userId);
            return forbidden();
        }
        return Result.success(resumeService.listAllResumes());
    }

    /** 解析概况：总数、成功、失败、解析中 */
    @GetMapping("/parse-summary")
    public Result<Map<String, Object>> parseSummary() {
        return Result.success(resumeService.parseSummary());
    }

    /** 最近 N 天每日上传量，供大盘趋势图使用 */
    @GetMapping("/parse-stats")
    public Result<List<Map<String, Object>>> parseStats(@RequestParam(defaultValue = "7") Integer days) {
        return Result.success(resumeService.parseStats(days == null ? 7 : days));
    }
}
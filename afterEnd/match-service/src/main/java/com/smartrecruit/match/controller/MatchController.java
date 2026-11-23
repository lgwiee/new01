package com.smartrecruit.match.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.DiagnoseResponse;
import com.smartrecruit.match.dto.GreetingDraftRequest;
import com.smartrecruit.match.dto.GreetingDraftResponse;
import com.smartrecruit.match.dto.MatchExplainRequest;
import com.smartrecruit.match.dto.MatchExplainResponse;
import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.dto.RecommendDetailResponse;
import com.smartrecruit.match.dto.RecommendItem;
import com.smartrecruit.match.dto.RecommendRequest;
import com.smartrecruit.match.entity.MatchRecord;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.service.DiagnoseService;
import com.smartrecruit.match.service.GreetingDraftService;
import com.smartrecruit.match.service.MatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Objects;

@Slf4j
@RestController
@RequestMapping("/api/match")
@RequiredArgsConstructor
public class MatchController {

    private final MatchService matchService;

    /** T211：简历诊断（JD 覆盖度）。纯计算，v1 不调模型。 */
    private final DiagnoseService diagnoseService;

    /** T211：招呼语草稿（只生成，不发送）。 */
    private final GreetingDraftService greetingDraftService;

    /**
     * 单次匹配计算（不落库）（T56/#5）。
     *
     * <p><b>改前的状态</b>：方法签名里没有 Authorization，请求体里的 {@code userId}
     * 由调用方随便填。虽然当前 service 实现只读 {@code resumeId}/{@code jobId}、
     * 并不使用 {@code userId}（所以这条暂时没有真实的写越权后果），
     * 但它和 {@code /save} 是同一个 DTO、同一个前端写法，
     * 一旦将来实现改成"按 userId 取简历"就会立刻变成越权口子。
     *
     * <p><b>改法</b>：与 T54/C-5 对 {@code /save} 的处理完全一致 ——
     * 必须登录，且 {@code userId} 一律以 token 为准、<b>请求体里的值直接覆盖掉</b>。
     *
     * <p><b>会不会打断演示</b>：不会。前端只有 {@code api/match.js} 里
     * {@code calculateMatch(resumeId, jobId)} 这个定义，<b>没有任何页面调用它</b>；
     * 真正的演示链路走的是 {@code /recommend}。
     *
     * <p><b>★ T67：三态映射与 {@code /explain} 对齐</b>。<b>改前的缺陷</b>是
     * 它调 {@code matchService.calculateMatch(request)}，而那个方法内部用的是
     * <b>吞掉下游业务码的 {@code getResume()}</b> ⇒
     * 「未登录 / 非本人 / 简历不存在」三种情况都被压成 {@code code 500 简历不存在}
     * （无 token 已在上面被挡成 401，但<b>非本人没被挡成 403</b>）。
     *
     * <p><b>改法</b>：把"读简历 + 判四态"提到本层（只有本层看得到下游业务码），
     * 复用与 {@code /explain} 同一份 {@link #resumeDenial}：
     * <pre>
     * 无 token → 401   非本人（含"非本人 + 不存在"，不泄露存在性）→ 403
     * 本人 + 不存在 → 404「简历不存在」   管理员 + 不存在 → 404
     * 下游调用没打通 → 503（如实报故障，不伪装成权限结论）
     * </pre>
     * 判完可见性再把简历传进 service，service 不再自己取一次（避免两次 Feign 往返）。
     */
    @PostMapping("/calculate")
    public Result<MatchResponse> calculateMatch(@RequestBody MatchRequest request,
                                                @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        // 校验放在鉴权之后：没登录就该是 401，不该因为"参数不全"先回 400
        // —— 与 /explain 同一顺序，免得未登录者靠参数探测出端点的参数形状。
        if (request == null || request.getResumeId() == null) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "resumeId 不能为空");
        }
        request.setUserId(currentUserId);

        // 简历由本层取（而不是 service 内部再取一次）：取这一趟的下游业务码
        // 就是判定 401/403/不存在的唯一依据，不能取完就扔（T62 同款手法）。
        Result<ResumeDTO> probe = matchService.loadResume(request.getResumeId());
        Result<MatchResponse> denial = resumeDenial(probe, authorization, request.getResumeId(), currentUserId);
        if (denial != null) {
            return denial;
        }

        MatchResponse response = matchService.calculateMatch(request, probe.getData());
        return Result.success(response);
    }

    /**
     * 保存匹配记录（T54/C-5）。
     *
     * <p><b>改前的状态</b>：{@code userId} 直接取自请求体，前端传谁就是谁 ——
     * 任何人都能把一条匹配记录<b>写到别人名下</b>（写越权）。这是本次唯一一条
     * "能改数据"的写越权，虽然只污染记录归属、不泄露隐私，但性质与
     * {@code PUT /api/user/{id}/blacklist} 是同一类。
     *
     * <p><b>改法</b>：{@code userId} 一律以 token 为准，
     * <b>请求体里传来的 userId 直接忽略</b>（不是"校验它是否等于 token 里的"，
     * 而是根本不看它 —— 少一条分支就少一处判断错的可能）。
     *
     * <p><b>会不会打断演示</b>：不会。正常路径下前端传的就是本人的 userId
     * （{@code MatchRecommend.vue} 从 {@code /api/user/info} 取的），与 token 一致；
     * 且当前前端页面<b>并没有</b>实际调用 {@code saveMatch}（只有 {@code api/match.js} 里的定义）。
     */
    @PostMapping("/save")
    public Result<MatchResponse> saveMatch(@RequestBody MatchRequest request,
                                           @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                           String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        request.setUserId(currentUserId);
        MatchResponse response = matchService.saveOrUpdateMatch(request);
        return Result.success(response);
    }

    /**
     * 智能推荐：拿一份简历对全部在招岗位批量打分，按分数倒序返回。
     *
     * <p>对应前端 {@code MatchRecommend.vue}（此前后端没有这个接口，页面是死的）。
     * 只算不存，需要落库时前端另调 {@code /api/match/save}。
     *
     * <p><b>T56/#5</b>：与 {@code /calculate} 同一处理 —— 必须登录，
     * {@code userId} 以 token 为准并覆盖请求体。改前它同样不读 Authorization，
     * 请求体里的 {@code userId} 形同虚设（service 只读 resumeId）。
     *
     * <p><b>★ T67：三态映射与 {@code /explain} 对齐（本单 §A）</b>。
     * <b>这是演示链路</b>（{@code MatchRecommend.vue} 用它），也是四个端点里
     * 最该把语义分清的一个：改前它同样走"吞掉下游业务码"的通道 ⇒
     * 用户拿别人的 resumeId 调用时收到的是 {@code code 500 简历不存在}，
     * 而不是应有的 403 —— 既误导用户，也让"无权"与"没有"不可区分。
     * 现在与 {@code /calculate}、{@code /explain} 用同一份 {@link #resumeDenial} 判四态。
     */
    @PostMapping("/recommend")
    public Result<List<RecommendItem>> recommend(@RequestBody RecommendRequest request,
                                                 @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                 String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        // 与 /explain、/calculate 同一顺序：先鉴权、再校验参数，避免未登录者探测参数形状。
        if (request == null || request.getResumeId() == null) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "resumeId 不能为空");
        }
        request.setUserId(currentUserId);

        Result<ResumeDTO> probe = matchService.loadResume(request.getResumeId());
        Result<List<RecommendItem>> denial = resumeDenial(probe, authorization, request.getResumeId(), currentUserId);
        if (denial != null) {
            return denial;
        }

        List<RecommendItem> items = matchService.recommend(request, probe.getData());
        return Result.success(items);
    }

    /**
     * 单条推荐详情，对应前端 {@code MatchDetail.vue}。
     *
     * <p>路径有 3 段，与下面的 {@code GET /{matchId}}（1 段）不会互相抢占。
     *
     * <p><b>T62：必须登录（无 token 401 / 非本人且非管理员 403）。</b>
     *
     * <p><b>改前到底是什么问题（T60 的定级已被推翻，照实写）</b>：
     * 这个端点既不读 Authorization、也不判归属，但<b>它并没有泄露数据</b> ——
     * 归属其实由 resume-service（T51/E3）挡住了，非本人拿到的是 403。
     * 真正的缺陷是<b>语义</b>：越权（403）、未登录（401）、不存在（500）
     * 三种情况全被伪装成 {@code code 500 简历不存在}，而 HTTP 恒为 200 ⇒
     * 只看 HTTP 码的巡检看不见，看业务码也分不清"无权"与"没有"。
     * 根因见 {@link #resumeDenial}（下游 code 被丢掉了）。
     *
     * <p><b>★ 一条必须知道的隐式依赖（T62 工单 3.3）</b>：
     * <b>归属校验的权威在 resume-service（T51/E3）</b>；match-service 读简历走 Feign，
     * 而 {@code Authorization} 是通过 {@code FeignAuthPropagationInterceptor}
     * 【隐式透传】的 —— 本文件任何一处都<b>没有</b>显式传 token。
     * <b>因此：改 resume-service 的鉴权（或改 Feign 拦截器）时，必须同步评估
     * 本文件这两个端点（本方法 与 {@code /explain}）。</b>
     */
    @GetMapping("/recommend/{resumeId}/{jobId}")
    public Result<RecommendDetailResponse> recommendDetail(@PathVariable Long resumeId,
                                                           @PathVariable Long jobId,
                                                           @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                           String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return TokenAuth.unauthorized();
        }

        // 简历由本层取（而不是 service 内部再取一次）：取这一趟的下游业务码
        // 就是判定 401/403/不存在的<b>唯一</b>依据，不能取完就扔。
        Result<ResumeDTO> probe = matchService.loadResume(resumeId);
        Result<RecommendDetailResponse> denial = resumeDenial(probe, authorization, resumeId, currentUserId);
        if (denial != null) {
            return denial;
        }

        RecommendDetailResponse response = matchService.getRecommendDetail(probe.getData(), jobId);
        return Result.success(response);
    }

    /**
     * 某人的匹配历史。
     *
     * <p><b>T51/E3</b>：原来不读 Authorization，任何人拼一个 userId 就能列出别人的
     * 匹配记录（看过哪些岗位、分数多少）。现在要求：本人或管理员（role=1）。
     *
     * <p><b>为什么不会影响演示</b>：前端 {@code MatchRecommend.vue} 的
     * {@code loadHistory()} 是先 {@code fetchUserInfo()} 拿到 userId、
     * 拿不到就提示"请先登录"，因此正常路径一定带着本人的 token。
     */
    @GetMapping("/user/{userId}")
    public Result<List<MatchRecord>> getUserMatches(@PathVariable Long userId,
                                                    @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                    String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        boolean owner = currentUserId.equals(userId);
        boolean admin = "1".equals(resolveRole(authorization));
        if (!owner && !admin) {
            log.warn("越权读取匹配历史被拒绝：目标 userId={}, 请求方 userId={}", userId, currentUserId);
            return Result.error(ResultCode.FORBIDDEN.getCode(), ResultCode.FORBIDDEN.getMessage());
        }
        List<MatchRecord> matches = matchService.getUserMatches(userId);
        return Result.success(matches);
    }

    /**
     * 以下解析逻辑 T56 起统一转调 {@link TokenAuth}，本类不再自己拼
     * {@code "Bearer "} 前缀和 role 字符串比较 —— 全项目只有那一份实现。
     * 保留私有方法只为不改动既有调用点签名，方法体已是纯转调。
     */
    private String resolveRole(String authorization) {
        return TokenAuth.role(authorization);
    }

    /** token 里的 role 是否为管理员，判定与 {@link TokenAuth#isAdmin} 同源。 */
    private boolean resolveIsAdmin(String authorization) {
        return TokenAuth.isAdmin(authorization);
    }

    /**
     * AI 增强解读（T16/P2）：匹配理由 / 面试准备建议 / 简历改进建议。
     *
     * <p><b>AI 那一半永不失败</b>：AI 不可用时返回 {@code aiAvailable=false} + 原因，
     * 规则匹配结论照常返回，页面其余部分必须正常（需求书 5.4）。
     *
     * <p>Authorization 头原样透传给 user-service —— 由它决定"用谁的 Key、扣谁的免费额度"。
     *
     * <p><b>T62：本端点改为必须登录（无 token 401 / 非本人且非管理员 403）。</b>
     * 改前的口径是"未登录也能用、给一条温和的降级提示"（见 {@code resolveUserId} 的说明），
     * 但那条降级分支<b>从来没被执行过</b>：{@code getResume()}（T67 已删除）在它之前就先抛了
     * {@code RESUME_NOT_FOUND}，所以无 token 与有 token 两条路都到不了它 —— 是<b>死代码</b>，
     * T62 已删除。保留的降级只有一种：{@link com.smartrecruit.match.service.rule.RuleAdviceGenerator}
     * 这个规则内核（T46），它不联网、不消耗额度、不会失败。
     *
     * <p>★ 隐式依赖与 {@link #recommendDetail} 同一句话：<b>归属权威在 resume-service，
     * token 靠 Feign 拦截器隐式透传，本文件没有显式传 token</b>；
     * 改下游鉴权或改拦截器时必须同步评估本端点。
     */
    @PostMapping("/explain")
    public Result<MatchExplainResponse> explain(@RequestBody MatchExplainRequest request,
                                               @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                               String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return TokenAuth.unauthorized();
        }
        // 校验放在鉴权之后：没登录就该是 401，不该因为"参数不全"先回 400
        // —— 否则未登录者能靠参数探测出端点的参数形状。
        if (request == null || request.getResumeId() == null) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "resumeId 不能为空");
        }

        Result<ResumeDTO> probe = matchService.loadResume(request.getResumeId());
        Result<MatchExplainResponse> denial = resumeDenial(probe, authorization, request.getResumeId(), currentUserId);
        if (denial != null) {
            return denial;
        }

        return Result.success(matchService.explain(authorization, probe.getData(), request));
    }

    /**
     * 简历诊断（T211 / 照 {@code docs/prompts/03-resume-diagnose.md} 实现）。
     *
     * <p>回答三个问题：岗位要求的技能命中哪些、缺哪些、覆盖率多少。
     * <b>覆盖率是纯集合运算</b>（{@code Σweight(hit) / Σweight(job)}），可以用 SQL 复核；
     * v1 <b>不调模型</b>，{@code advice} 恒为空数组，前端在没有 advice 时不渲染建议区。
     *
     * <p><b>为什么放在本类而不是新开一个 Controller</b>：这里已经有现成的
     * {@link #resumeDenial} 四态判定（401 / 403 / 404 / 503）。诊断与
     * {@code /explain}、{@code /recommend/{resumeId}/{jobId}} 读的是同一份简历、同一套归属规则，
     * 另起一份判定就是给自己留一个"两处逻辑漂移"的口子。
     *
     * <p><b>路径不会和 {@code GET /{matchId}} 抢</b>：{@code /diagnose} 是字面量路径，
     * Spring 的路径匹配对字面量的优先级高于路径变量，所以它不会被当成 {@code matchId=diganose}。
     *
     * <p>返回里的三种"没有"必须区分开（详见 {@link com.smartrecruit.match.dto.DiagnoseResponse}）：
     * 岗位无技能 → {@code coverage=null + reason=no_job_skill}（<b>不许拿标题猜技能</b>）；
     * 简历无技能 → {@code coverage=0} + 一条"先完善技能"的 advice。
     */
    @GetMapping("/diagnose")
    public Result<DiagnoseResponse> diagnose(@RequestParam(value = "resumeId", required = false) Long resumeId,
                                            @RequestParam(value = "jobId", required = false) Long jobId,
                                            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                            String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return TokenAuth.unauthorized();
        }
        // 与 /explain 同一顺序：先鉴权、再校验参数，避免未登录者探测参数形状。
        if (resumeId == null || jobId == null) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "resumeId 与 jobId 都不能为空");
        }

        Result<ResumeDTO> probe = matchService.loadResume(resumeId);
        Result<DiagnoseResponse> denial = resumeDenial(probe, authorization, resumeId, currentUserId);
        if (denial != null) {
            return denial;
        }

        return Result.success(diagnoseService.diagnose(probe.getData(), jobId));
    }

    /**
     * 打招呼语草稿（T211 / 照 {@code docs/prompts/05-greeting-draft.md} 实现）。
     *
     * <p><b>只生成、不发送</b>：返回一段 60~120 字的文案给用户复制，系统不代发、
     * 不登录任何招聘平台、不读 Cookie、不模拟点击。这一点写在这里是因为它是本端点的红线，
     * 不是"暂时没做"。
     *
     * <p><b>永不 500</b>：模型超时 / 输出含手机号邮箱薪资 / 技能完全不重合 ——
     * 一律返回模板兜底（{@code fallback=true} 且带 {@code note}），HTTP 200。
     *
     * <p>身份与归属判定与 {@code /explain} 完全相同（同一份 {@link #resumeDenial}），
     * 因为生成草稿要用到简历里的技能与经历，拿别人的 resumeId 生成是越权取材。
     */
    @PostMapping("/greeting-draft")
    public Result<GreetingDraftResponse> greetingDraft(@RequestBody(required = false) GreetingDraftRequest request,
                                                       @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                       String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return TokenAuth.unauthorized();
        }
        if (request == null || request.getResumeId() == null || request.getJobId() == null) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "resumeId 与 jobId 都不能为空");
        }

        Result<ResumeDTO> probe = matchService.loadResume(request.getResumeId());
        Result<GreetingDraftResponse> denial =
                resumeDenial(probe, authorization, request.getResumeId(), currentUserId);
        if (denial != null) {
            return denial;
        }

        return Result.success(greetingDraftService.draft(authorization, probe.getData(), request.getJobId()));
    }

    /**
     * T62：把「读简历」这一步的**下游业务码**翻译成本端点对外的业务码。
     *
     * <p><b>为什么必须在这一层翻译</b>：resume-service 的实测合同是
     * 「HTTP 一律 200，靠业务码区分」——
     *
     * <table border="1">
     *   <tr><th>场景</th><th>业务 code</th><th>message</th><th>data</th></tr>
     *   <tr><td>本人</td><td>200</td><td>操作成功</td><td>简历对象</td></tr>
     *   <tr><td>管理员</td><td>200</td><td>操作成功</td><td>简历对象</td></tr>
     *   <tr><td>非本人</td><td>403</td><td>无权限访问</td><td>null</td></tr>
     *   <tr><td>无 token</td><td>401</td><td>未授权，请先登录</td><td>null</td></tr>
     *   <tr><td>简历不存在</td><td>700</td><td>简历不存在</td><td>null</td></tr>
     * </table>
     *
     * <p><b>T171 起「简历不存在」的业务码是 700</b>（改前是 500）：resume-service 那边
     * 换成了 {@code BusinessException(RESUME_NOT_FOUND)}，码由 {@code GlobalExceptionHandler}
     * 原样回出。本方法的 ④ 分支本来就不认具体码（"其余非 200 一律处理"），
     * 所以行为一行没变 —— 只有日志里那个 {@code 下游 code=} 从 500 变成 700。
     * <p>HTTP 侧同样没变：Feign 调用带 {@code X-SR-Feign-Call: 1}，
     * {@code ResultStatusAdvice} 对这条通道保持 200+code，不会被 700→404 的映射波及。
     *
     * <p>改前 {@code MatchServiceImpl.getResume()} 写的是
     * {@code return resumeFeignClient.getResumeById(resumeId).getData();} ——
     * <b>把 code 丢掉了</b>，于是 401/403/不存在三种情况全被压成 {@code null}，
     * 上层一律 {@code throw new RuntimeException(RESUME_NOT_FOUND)} ⇒ 被
     * {@code GlobalExceptionHandler} 接成 <b>code 500「简历不存在」</b>。这就是本单的根因。
     *
     * <p><b>不泄露存在性（工单 §3.1.4）</b>：非管理员看到的「不存在」与「无权」
     * 必须是**同一个 403** —— 否则拿 403 与 500 的差别一探，就知道某个 resumeId 到底存不存在。
     * 只有管理员才把「不存在」与 403 分开（他不缺这个信息，本来就被允许读全部）。
     * ⚠️ 边界：resume-service 自身是"先判不存在、再判归属"，
     * <b>直接打 resume-service 仍能用 500/403 的差别探测存在性</b>；本层遮住了，
     * 上游那处按工单 §7.1 不许动，已在交付报告里单列。
     *
     * <p><b>本层不是第一道防线</b>：归属的真正权威仍然是 resume-service（T51/E3）；
     * 这里做的是 (a) 把它的结论翻译准确、(b) 加一道本地归属比对作为纵深防御的第二道。
     *
     * @param probe          {@link MatchService#loadResume} 的原始应答；null = 调用没打通
     * @param authorization  原始 Authorization 头（用于判管理员，以及回 401 时统一格式）
     * @param resumeId       仅用于日志
     * @param currentUserId  已解析出的请求方 userId
     * @return {@code null} 表示放行；非 null 表示应当直接返回给调用方的错误响应
     */
    private <T> Result<T> resumeDenial(Result<ResumeDTO> probe, String authorization,
                                       Long resumeId, Long currentUserId) {
        boolean admin = resolveIsAdmin(authorization);

        // ① 调用没打通（超时 / 503 / Nacos 抖动 / 响应体解析不了）。
        //    这不是"业务拒绝"，绝不能伪装成 403 或"简历不存在" —— 那会把一次故障
        //    说成一个权限结论。如实回 503，由调用方决定重试。
        if (probe == null) {
            log.error("读取简历失败：resume-service 调用未打通，resumeId={}, 请求方 userId={}",
                    resumeId, currentUserId);
            return Result.error(ResultCode.SERVICE_UNAVAILABLE.getCode(),
                    ResultCode.SERVICE_UNAVAILABLE.getMessage());
        }

        Integer code = probe.getCode();

        // ② 下游说"你没登录"（token 过期、密钥轮换、拦截器没把 token 带下去）。
        //    改前这一步会被压成 500"简历不存在"，调用方只会看到一句莫名其妙的文案。
        if (ResultCode.UNAUTHORIZED.getCode().equals(code)) {
            log.warn("下游判定未授权（本层按原样回 401）：resumeId={}, 请求方 userId={}", resumeId, currentUserId);
            return TokenAuth.unauthorized();
        }

        // ③ 下游放行。再做一次本地归属比对（纵深防御的第二道）：
        //    万一将来 resume-service 的归属校验被放开或被改坏，这里仍然拦得住。
        if (ResultCode.SUCCESS.getCode().equals(code) && probe.getData() != null) {
            ResumeDTO resume = probe.getData();
            if (!Objects.equals(resume.getUserId(), currentUserId) && !admin) {
                log.warn("越权读取简历被拒绝（本地归属比对）：resumeId={}, ownerUserId={}, 请求方 userId={}",
                        resumeId, resume.getUserId(), currentUserId);
                return TokenAuth.forbidden();
            }
            return null;
        }

        // ④ 其余非 200（下游 403 / 700"简历不存在"（T171 前是 500） / 404 / 任何意料之外的码）
        if (admin) {
            // 管理员允许读全部，"查不到"对他不是敏感信息，所以可以与 403 分开。
            // 用 404 + "简历不存在"，比笼统的 500 更能说明"这条记录确实没有"。
            log.warn("管理员读取简历未命中：resumeId={}, 下游 code={}, message={}",
                    resumeId, code, probe.getMessage());
            return Result.error(ResultCode.NOT_FOUND.getCode(), ResultCode.RESUME_NOT_FOUND.getMessage());
        }

        // 非管理员：下游给 403 还是 500"简历不存在"一律 403 —— 两者必须不可区分。
        // 原始 code 只进日志：可观测性留在这里，不泄给调用方。
        log.warn("拒绝读取简历（统一按无权处理，不区分存在与否）：resumeId={}, 请求方 userId={}, 下游 code={}, message={}",
                resumeId, currentUserId, code, probe.getMessage());
        return TokenAuth.forbidden();
    }

    /**
     * 从 Authorization 头解析 userId；解析失败返回 {@code null}（不抛异常）。
     *
     * <p><b>T62 起：本类所有端点都是"必须登录"</b>，一律
     * {@code resolveUserId(...) == null} ⇒ 401。所以这里的 null <b>只表示"没登录"</b>，
     * 不再有"没登录也放它降级跑"的含义。
     *
     * <p><b>改前的注释已经与事实不符，这里改成事实</b>：原文写的是
     * 「explain 是"可有可无的增强"，未登录时应该拿到一条温和的降级提示，而不是一个 401」——
     * 那句在实现上<b>从未成立</b>：{@code MatchServiceImpl.explain()} 在到达降级分支之前
     * 就先抛了 {@code RESUME_NOT_FOUND}（查不到简历），而有 token 时 {@code userId != null}
     * 又根本进不去那个分支 ⇒ <b>两条路都到不了它，是一段死代码</b>。T62 已删除该分支。
     *
     * <p>仍然返回 null 而不抛异常：401/403 是<b>业务码</b>，统一由各端点在 Controller 里
     * 显式 {@code return Result.error(...)}；不要靠异常穿透到 {@code GlobalExceptionHandler}
     * —— 那会被压成 {@code code 500}（这正是 T62 要修的根因）。
     */
    private Long resolveUserId(String authorization) {
        return TokenAuth.userId(authorization);
    }

    /**
     * 单条匹配记录（含 {@code scoreDetail}）（T54/C-4）。
     *
     * <p><b>改前的状态</b>：不读 Authorization，拼一个自增 matchId 就能读到
     * 别人的匹配明细（看过哪个岗位、各项得分怎么来的）。不含姓名手机，
     * 但属于"别人的行为数据"。
     *
     * <p><b>改法</b>：与 {@code GET /api/match/user/{userId}}（T51/E3）同一口径 ——
     * 本人或管理员可读，其余 403。
     *
     * <p><b>会不会打断演示</b>：不会。全仓搜过，前端<b>没有页面</b>调这个端点
     * （只有 {@code api/match.js} 里的 {@code getMatchDetail} 定义），也没有 Feign 调用方。
     */
    @GetMapping("/{matchId}")
    public Result<MatchRecord> getMatchDetail(@PathVariable Long matchId,
                                              @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                              String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        MatchRecord match = matchService.getMatchDetail(matchId);
        if (match == null) {
            // 用业务码 900（"匹配记录不存在"），不要拿 500 表示"没找到" ——
            // 500 会被读成服务器出错，而这里只是一个正常的查无此记录。
            return Result.error(ResultCode.MATCH_NOT_FOUND.getCode(), ResultCode.MATCH_NOT_FOUND.getMessage());
        }
        if (!currentUserId.equals(match.getUserId()) && !"1".equals(resolveRole(authorization))) {
            log.warn("越权读取匹配记录被拒绝：matchId={}, ownerUserId={}, 请求方 userId={}",
                    matchId, match.getUserId(), currentUserId);
            return Result.error(ResultCode.FORBIDDEN.getCode(), ResultCode.FORBIDDEN.getMessage());
        }
        return Result.success(match);
    }

    /**
     * 切换"收藏"（T56/#4）。
     *
     * <p><b>改前的状态</b>：不读 Authorization，任何人拼一个自增 matchId 就能把
     * <b>别人</b>的匹配记录反复收藏/取消收藏 —— 改的是别人的数据（写越权），
     * 虽然不泄露隐私，但会让对方历史里的收藏状态被远程拨动。
     *
     * <p><b>改法</b>：与 {@code GET /api/match/{matchId}}（T54/C-4）同一口径 ——
     * 无 token → 401；记录不存在 → 900（MATCH_NOT_FOUND）；非本人且非管理员 → 403。
     *
     * <p><b>会不会打断演示</b>：不会。全仓搜过，前端只有 {@code api/match.js} 里
     * {@code toggleFavorite} 的定义，<b>没有页面调用</b>，也没有 Feign 调用方。
     */
    @PutMapping("/favorite/{matchId}")
    public Result<Void> toggleFavorite(@PathVariable Long matchId,
                                       @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                       String authorization) {
        return toggleFlag(matchId, authorization, true);
    }

    /**
     * 切换"忽略"（T56/#4）。与 {@link #toggleFavorite} 同口径，只是改的字段不同。
     */
    @PutMapping("/ignore/{matchId}")
    public Result<Void> toggleIgnore(@PathVariable Long matchId,
                                     @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                     String authorization) {
        return toggleFlag(matchId, authorization, false);
    }

    /**
     * 收藏 / 忽略两个切换端点的公共体：先认证、再查记录、再判归属，最后才改。
     *
     * <p>两个端点的判定完全一样，只有"改哪个字段"不同，所以把判定收在一处，
     * 避免将来给收藏补了一条规则、却忘了给忽略补 —— 那正是本次要防的"两处逻辑漂移"。
     *
     * @param favorite true 走 {@code toggleFavorite}，false 走 {@code toggleIgnore}
     */
    private Result<Void> toggleFlag(Long matchId, String authorization, boolean favorite) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        MatchRecord record = matchService.getMatchDetail(matchId);
        if (record == null) {
            return Result.error(ResultCode.MATCH_NOT_FOUND.getCode(), ResultCode.MATCH_NOT_FOUND.getMessage());
        }
        if (!currentUserId.equals(record.getUserId()) && !resolveIsAdmin(authorization)) {
            log.warn("越权切换匹配标记被拒绝：matchId={}, 操作={}, ownerUserId={}, 请求方 userId={}",
                    matchId, favorite ? "favorite" : "ignore", record.getUserId(), currentUserId);
            return Result.error(ResultCode.FORBIDDEN.getCode(), ResultCode.FORBIDDEN.getMessage());
        }
        if (favorite) {
            matchService.toggleFavorite(matchId);
        } else {
            matchService.toggleIgnore(matchId);
        }
        return Result.success(null);
    }
}

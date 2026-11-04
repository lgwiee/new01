package com.smartrecruit.resume.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.resume.dto.ParseStatusResponse;
import com.smartrecruit.resume.entity.Resume;
import com.smartrecruit.resume.entity.ResumeEducation;
import com.smartrecruit.resume.entity.ResumeSkill;
import com.smartrecruit.resume.entity.ResumeWorkExperience;
import com.smartrecruit.resume.mapper.MatchRecordCleanupMapper;
import com.smartrecruit.resume.mapper.ResumeEducationMapper;
import com.smartrecruit.resume.mapper.ResumeMapper;
import com.smartrecruit.resume.mapper.ResumeSkillMapper;
import com.smartrecruit.resume.mapper.ResumeWorkExperienceMapper;
import com.smartrecruit.resume.service.ResumeParseService;
import com.smartrecruit.resume.service.ResumeService;
import com.smartrecruit.resume.util.ResumeErrorCodes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeServiceImpl implements ResumeService {

    private final ResumeMapper resumeMapper;
    private final ResumeParseService resumeParseService;

    // T80/P1-b：删简历时要先清掉的四张子表（全部是对 resume.id 的 RESTRICT 外键）
    private final ResumeEducationMapper resumeEducationMapper;
    private final ResumeSkillMapper resumeSkillMapper;
    private final ResumeWorkExperienceMapper resumeWorkExperienceMapper;
    private final MatchRecordCleanupMapper matchRecordCleanupMapper;

    private static final String UPLOAD_DIR = "./uploads/resumes/";

    // ==================== T79/F3' 上传与解析加固 ====================

    /**
     * 允许的简历扩展名（白名单，全部小写；比对时会统一转小写所以大小写不敏感）。
     *
     * <p><b>为什么必须是白名单</b>：改前这段逻辑完全不判扩展名，
     * 实测把 {@code shell.jsp} 传上去也被照收（文件落在 nginx 站点的 uploads 下、
     * 且 Nginx 没有配执行 PHP/JSP 的能力，所以它不是直接 RCE —— 但"能存成什么类型的文件"
     * 这件事本就应该由我们先说清楚，不该指望下游恰好配对了）。
     * 黑名单（"禁掉 jsp/jspx/php"）永远在追赶昨天的新后缀，白名单一次堵死。
     *
     * <p><b>为什么只有这四个</b>：{@code ResumeTextExtractor} 实际能解析的就 pdf/doc/docx/txt。
     * 多放行一种（比如 png）只会得到一个必然解析失败、却照样占着磁盘的记录。
     *
     * <p><b>T84 追加 jpg/jpeg/png</b>：上面那句"多放行一种只会得到必然解析失败"的前提已经不成立 ——
     * 现在 {@code ResumeTextExtractor} 对图片走 OCR，图片简历是真能解析出内容的。
     * 于是白名单扩到七种；<b>仍然只放行"确实能处理"的类型</b>，不是一个都不筛。
     * 体积闸门（{@code MAX_PARSE_BYTES}）与频控口径<b>一概不变</b>：图片同样受 20 MB 与频控约束，
     * 没有给图片开任何小灶。
     */
    private static final Set<String> ALLOWED_EXTENSIONS =
            Set.of("pdf", "doc", "docx", "txt", "jpg", "jpeg", "png");

    /**
     * 解析频控窗口与次数上限定义在 {@link ResumeService} 接口上
     * （{@code PARSE_WINDOW_MS} / {@code PARSE_MAX_IN_WINDOW}）—— 与 Controller 共用，
     * 这里不要另起一个 private 副本：同名私有字段会<b>隐藏</b>接口常量，
     * 两边各改一边时不会报任何错，只是数字悄悄对不上。
     */

    /**
     * userId -&gt; 该用户最近若干次解析的时间戳。内存计数（同 T78/T79/F6 的取舍）。
     */
    private final Map<Long, Deque<Long>> recentParses = new ConcurrentHashMap<>();

    @Override
    public Long uploadResume(Long userId, MultipartFile file) {
        // ── T68/§B-1 第 2 道防线 ──────────────────────────────────────
        // 断言放在**所有副作用之前**：一是别往磁盘写文件，二是更重要的 ——
        // 不能靠 DB 的 NOT NULL 去兜底。改前正是这个缺口让匿名请求一路走到了
        // `INSERT INTO resume`，并把原始 SQL 当成错误消息回了出去。
        //
        // 这里抛 IllegalArgumentException（GlobalExceptionHandler 映射为 400 + 原文），
        // 而不是伪造一个 401：项目对"未登录"的口径是**在 Controller / Filter 层返回 401**，
        // 让异常穿透到全局处理器只会得到 code=500（ResumeController 里对这一点有专门说明）。
        // 本类拿不到 HTTP 语义，所以它只负责一件事 —— **fail-closed，绝不落库**。
        if (userId == null) {
            throw new IllegalArgumentException("未登录：上传简历需要有效身份（userId 为空）");
        }

        try {
            Path uploadPath = Paths.get(UPLOAD_DIR);
            if (!Files.exists(uploadPath)) {
                Files.createDirectories(uploadPath);
            }

            String originalFileName = file.getOriginalFilename();
            String extension = "";
            if (originalFileName != null && originalFileName.contains(".")) {
                extension = originalFileName.substring(originalFileName.lastIndexOf("."));
            }

            // ── T79/F3'-1 扩展名白名单 ───────────────────────────────────
            // 位置刻意放在 Files.copy 之前：不合规的文件连磁盘都不碰，
            // 而不是"先落盘再说"（那会让 uploads 目录变成任意类型的堆场）。
            // 取"最后一个点"之后的部分：像 "a.tar.jsp" 这种双层后缀，
            // 只会拿到 ".jsp"，于是被白名单挡下 —— 反过来用 indexOf 就会误判成 tar。
            checkExtension(extension);

            String newFileName = UUID.randomUUID().toString() + extension;
            Path filePath = uploadPath.resolve(newFileName);
            Files.copy(file.getInputStream(), filePath);

            Resume resume = new Resume();
            resume.setUserId(userId);
            resume.setVersion(1);
            resume.setFileUrl(filePath.toString());
            resume.setParseStatus(0);
            resume.setCreatedAt(LocalDateTime.now());
            resume.setUpdatedAt(LocalDateTime.now());

            resumeMapper.insert(resume);

            // T79/F3'：走统一的解析闸门（含频控与体积检查）。
            // 被拦下时不会回滚这条简历记录 —— 文件已经上传成功了，
            // 只是不自动触发解析，状态会被标成"失败"并在 error_message 里写清原因，
            // 用户稍后在页面上手动点"重新解析"即可。
            parseResumeAsync(resume.getId(), userId);

            return resume.getId();
        } catch (IOException e) {
            log.error("文件上传失败：", e);
            throw new RuntimeException(ResultCode.RESUME_UPLOAD_ERROR.getMessage());
        }
    }

    @Override
    public ParseStatusResponse getParseStatus(Long resumeId) {
        Resume resume = resumeMapper.selectById(resumeId);
        if (resume == null) {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }

        ParseStatusResponse response = new ParseStatusResponse();
        response.setResumeId(resume.getId());
        response.setStatus(resume.getParseStatus());
        response.setStatusText(getStatusText(resume.getParseStatus()));
        // 失败原因持久化在 resume.error_message 里，前端可据此区分
        // "文件损坏" / "AI key 无效" / "网络超时"，不用再翻后端日志
        // T105：库里存的是 "码|人话"，这里拆成两个字段 —— 前端认码、界面显示人话
        response.setErrorCode(ResumeErrorCodes.codeOf(resume.getErrorMessage()));
        response.setErrorMessage(ResumeErrorCodes.textOf(resume.getErrorMessage()));
        response.setCreatedAt(resume.getCreatedAt());

        return response;
    }

    @Override
    public Resume getResumeById(Long resumeId) {
        Resume resume = resumeMapper.selectById(resumeId);
        if (resume == null) {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }
        return decorate(resume);
    }

    @Override
    public List<Resume> getResumeList(Long userId) {
        List<Resume> list = resumeMapper.selectByUserId(userId);
        if (list != null) {
            list.forEach(ResumeServiceImpl::decorate);
        }
        return list;
    }

    /**
     * 把库里 {@code "RESUME_NOT_RECOGNIZED|没有识别到…"} 这种复合值拆成
     * {@code errorCode} + 干净文案（T105）。
     *
     * <p>只动**不落库**的瞬时字段：{@code errorMessage} 本身留在实体里的是人话，
     * 因为前端界面直接渲染它。原始串仍在 DB 里，下一次读取还能拆。
     */
    private static Resume decorate(Resume resume) {
        if (resume == null || resume.getErrorMessage() == null) {
            return resume;
        }
        resume.setErrorCode(ResumeErrorCodes.codeOf(resume.getErrorMessage()));
        resume.setErrorMessage(ResumeErrorCodes.textOf(resume.getErrorMessage()));
        return resume;
    }

    /**
     * 手工填写 / 修改简历基础信息（T105）。
     *
     * <p>用 {@code LambdaUpdateWrapper} 而不是 {@code updateById}：后者按 MyBatis-Plus
     * 默认的 NOT_NULL 策略拼 SET，<b>null 字段会被跳过</b> —— 用户把手机号清空的意图
     * 就落不下去（想清掉 error_message 也是同理）。这里显式 set 每个字段，
     * "传了就写，传 null 就清空"。
     */
    @Override
    public Resume updateBasicInfo(Long resumeId, String fullName, String phone, String email,
                                  String expectedCity, String summary) {
        String name = blankToNull(fullName);
        if (name == null) {
            throw new IllegalArgumentException("姓名不能为空");
        }

        LocalDateTime now = LocalDateTime.now();
        resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                .eq(Resume::getId, resumeId)
                .set(Resume::getFullName, cut(name, 20))
                .set(Resume::getPhone, normalizePhone(phone))
                .set(Resume::getEmail, cut(blankToNull(email), 50))
                .set(Resume::getExpectedCity, cut(blankToNull(expectedCity), 20))
                .set(Resume::getSummary, blankToNull(summary))
                // 手工数据已就绪 = 可被匹配使用（理由见接口注释）
                .set(Resume::getParseStatus, 1)
                // 清掉"未识别/解析失败"的原因，否则列表里会一直挂着那条提示
                .set(Resume::getErrorMessage, null)
                .set(Resume::getUpdatedAt, now));

        log.info("简历基础信息已手工更新：resumeId={}, 姓名={}", resumeId, name);
        return decorate(resumeMapper.selectById(resumeId));
    }

    /** 列宽截断（与解析链路的 truncate 同一口径，超长会撞 Data too long）。 */
    private static String cut(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String s = value.trim();
        return s.length() <= maxLength ? s : s.substring(0, maxLength);
    }

    /** 手机号只留数字，超 11 位取后 11 位（列宽 varchar(11)）。 */
    private static String normalizePhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return null;
        }
        return digits.length() > 11 ? digits.substring(digits.length() - 11) : digits;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    /**
     * 删简历：先清子表，再删文件，最后删主表（T80/P1-b）。
     *
     * <p><b>改前的实际行为（读码确认 + 已用本库数据核对）</b>：这里直接
     * {@code resumeMapper.deleteById(resumeId)}。而本库里有<b>四张</b>表对
     * {@code resume.id} 建了 {@code RESTRICT} 外键：
     * {@code resume_education}(fk_edu_resume)、{@code resume_skill}(fk_rs_resume)、
     * {@code resume_work_experience}(fk_work_resume)、<b>{@code match_record}(fk_mr_resume)</b>。
     * 只要简历被解析过（有教育/技能/工作经历）或被匹配过（有 match_record），
     * 删除就会撞外键 → MyBatis 异常 → 全局处理器判定为"数据库异常" → 前端只看到一句 500。
     * 本库现有的那 1 条简历就带着 edu 1 / skill 11 / work 1 / match_record 12 条子数据，
     * 也就是说<b>当前线上任何一次删除都必然失败</b>。
     *
     * <p><b>为什么是"先删子表"而不是"给外键加 ON DELETE CASCADE"</b>：后者要
     * {@code ALTER TABLE}，属于改表结构（工单明令禁止，且毕设库不该由代码去改约束）；
     * 而且 CASCADE 是<b>静默</b>的 —— 删一份简历连带抹掉 12 条匹配记录却没有任何一行日志，
     * 出问题时无从追溯。显式删可以在日志里留下"清了多少行"。
     *
     * <p><b>为什么要 {@code @Transactional}</b>：四条 DELETE + 一条 DELETE 主表
     * 必须同生共死。没有事务的话，"子表清完了但主表删失败"会留下
     * 一份<b>没有教育/技能/经历的空壳简历</b>，那比删不掉更难解释。
     *
     * <p>⚠️ <b>已知不完美（写进报告）</b>：磁盘上的文件删除<b>不在</b>事务里
     * —— 文件系统不参与数据库事务。所以极端情况下（子表清完、文件删掉、主表删失败回滚）
     * 会出现"文件没了但简历还在"。这是改前就有的行为，本单<b>没有</b>顺手改它：
     * 修法应当是把文件删除挪到事务提交之后（{@code TransactionSynchronization}），
     * 那属于范围外，留给后续工单。
     */
    @Transactional(rollbackFor = Exception.class)
    @Override
    public void deleteResume(Long resumeId) {
        Resume resume = resumeMapper.selectById(resumeId);
        if (resume == null) {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }

        // ── T80/P1-b：先清子表（顺序无关，但按"从属关系"排：明细 → 匹配 → 主表）──
        int edu = resumeEducationMapper.delete(
                new LambdaQueryWrapper<ResumeEducation>().eq(ResumeEducation::getResumeId, resumeId));
        int skill = resumeSkillMapper.delete(
                new LambdaQueryWrapper<ResumeSkill>().eq(ResumeSkill::getResumeId, resumeId));
        int work = resumeWorkExperienceMapper.delete(
                new LambdaQueryWrapper<ResumeWorkExperience>().eq(ResumeWorkExperience::getResumeId, resumeId));
        // match_record 属于 match-service，这里直连是本单唯一的跨服务妥协，理由见该 mapper 的注释。
        int match = matchRecordCleanupMapper.deleteByResumeId(resumeId);
        log.info("删除简历 {} 前清理子表：education={}, skill={}, work={}, match_record={}",
                resumeId, edu, skill, work, match);

        // T80/P1-b 顺带：改前这里无条件 Paths.get(resume.getFileUrl())，
        // 而 file_url 允许为 NULL（本库现有那条简历就是 NULL）→ Paths.get(null) 直接 NPE，
        // 被全局处理器翻成一句毫不相关的"数据不存在"。
        // 这是让"删得掉"这件事能被真正验证到所必需的一行防御，不改它 P1-b 的验收跑不过。
        String fileUrl = resume.getFileUrl();
        if (fileUrl != null && !fileUrl.isBlank()) {
            try {
                Path filePath = Paths.get(fileUrl);
                if (Files.exists(filePath)) {
                    Files.delete(filePath);
                }
            } catch (IOException | InvalidPathException e) {
                log.warn("删除文件失败：fileUrl={}", fileUrl, e);
            }
        }

        resumeMapper.deleteById(resumeId);
    }

    /**
     * 交给独立的 ResumeParseService Bean 执行。
     *
     * <p>不能直接在本类里 @Async：uploadResume() 里 this.parseResumeAsync(...)
     * 是自调用，绕不过 AOP 代理，@Async 不生效，解析会同步阻塞上传接口。
     * （接了 DeepSeek 后一次解析十几秒，同步跑前端直接超时。）
     *
     * <p><b>T79/F3' 之后它多了一层职责</b>：这里是<b>所有解析请求的唯一入口</b>
     * （显式 parse + 上传后自动解析两条路都汇聚过来），所以两道闸门放在这里最省事，
     * 也最不容易被将来新增的入口绕过。被拦下时<b>不会</b>静默返回：
     * 简历会被标成 status=2 并把原因写进 error_message，前端轮询
     * {@code /status/{resumeId}} 能看到。
     */
    @Override
    public boolean parseResumeAsync(Long resumeId, Long userId) {
        // 闸门一：频控（先扣额度再干活 —— 反过来先干活的话，被拒的那几次也烧过钱了）
        if (!consumeParseQuota(userId)) {
            markParseFailed(resumeId, "解析过于频繁：每 " + (PARSE_WINDOW_MS / 60_000)
                    + " 分钟最多 " + PARSE_MAX_IN_WINDOW + " 次，请稍后再试");
            return false;
        }

        // 闸门二：体积 —— 必须在"提取正文"之前。
        // ResumeTextExtractor 里的 MAX_CHARS 截断发生在提取之后，挡不住资源消耗，
        // 所以这里是真正有效的那道闸。
        Resume resume = resumeMapper.selectById(resumeId);
        String tooLarge = tooLargeReason(resume);
        if (tooLarge != null) {
            markParseFailed(resumeId, tooLarge);
            return false;
        }

        resumeParseService.parseAsync(resumeId);
        return true;
    }

    /** {@inheritDoc}（只看不记，给 Controller 的即时反馈用） */
    @Override
    public boolean hasParseQuota(Long userId) {
        if (userId == null) {
            return false;
        }
        Deque<Long> stamps = recentParses.get(userId);
        if (stamps == null) {
            return true;
        }
        long now = System.currentTimeMillis();
        synchronized (stamps) {
            long alive = stamps.stream().filter(t -> now - t <= PARSE_WINDOW_MS).count();
            return alive < PARSE_MAX_IN_WINDOW;
        }
    }

    /**
     * 扩展名白名单校验（T79/F3'-1）。
     *
     * @param extension 含点的后缀，如 ".pdf"；无扩展名时是 ""，同样会被拒
     */
    private void checkExtension(String extension) {
        String bare = extension.startsWith(".") ? extension.substring(1) : extension;
        // Locale.ROOT：避免土耳其语环境下 "I".toLowerCase() 变成无点 i 这类踩坑
        if (bare.isEmpty() || !ALLOWED_EXTENSIONS.contains(bare.toLowerCase(Locale.ROOT))) {
            String shown = bare.isEmpty() ? "（无扩展名）" : "." + bare;
            throw new IllegalArgumentException(
                    "不支持的文件类型" + shown + "，仅支持 pdf / doc / docx / txt / jpg / jpeg / png");
        }
    }

    /**
     * 扣一次解析配额，通过返回 true。
     *
     * <p>检查与记录在同一把锁里完成（同 T78/T79/F6 的写法），避免并发请求同时挤过检查。
     * 计的是<b>发起次数</b>而非成功次数：点了就扣，解析失败也照样扣一次 ——
     * 不这样的话，"故意让它失败"就成了一个免费的无限循环。
     */
    private boolean consumeParseQuota(Long userId) {
        if (userId == null) {
            return false;
        }
        Deque<Long> stamps = recentParses.computeIfAbsent(userId, k -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        synchronized (stamps) {
            while (!stamps.isEmpty() && now - stamps.peekFirst() > PARSE_WINDOW_MS) {
                stamps.pollFirst();
            }
            if (stamps.size() >= PARSE_MAX_IN_WINDOW) {
                return false;
            }
            stamps.addLast(now);
        }
        recentParses.entrySet().removeIf(e -> {
            Deque<Long> d = e.getValue();
            synchronized (d) {
                return d.isEmpty() || now - d.peekLast() > PARSE_WINDOW_MS;
            }
        });
        return true;
    }

    /**
     * 文件是否超过单次解析上限 —— 注意是对<b>磁盘上已存的文件</b>量的，
     * 而不是对 MultipartFile.getSize()：后者在上传那一刻才知道，
     * 而这里要覆盖的也包括"以前上传的老文件"。
     */
    private String tooLargeReason(Resume resume) {
        if (resume == null || resume.getFileUrl() == null || resume.getFileUrl().isBlank()) {
            return null;   // 没有文件路径时交给下游 extractText 报"缺少文件路径"，别抢它的措辞
        }
        try {
            long bytes = Files.size(Paths.get(resume.getFileUrl()));
            if (bytes > MAX_PARSE_BYTES) {
                return String.format("文件过大（%.1f MB），超过单次解析上限 %d MB，已跳过解析。"
                                + "请压缩后重新上传。",
                        bytes / 1024.0 / 1024.0, MAX_PARSE_BYTES / 1024 / 1024);
            }
        } catch (IOException e) {
            // 量不出大小不该变成"放行"：宁可让它失败并写明原因，
            // 也不要让一个读不到的文件悄悄走进 AI 调用。
            return "无法读取简历文件（" + e.getClass().getSimpleName() + "），已跳过解析";
        }
        return null;
    }

    /**
     * 把被闸门拦下的结果写回简历，让前端能看见原因。
     *
     * <p>必须显式 .set()：MyBatis-Plus 默认字段策略是 NOT_NULL，
     * 用 updateById 时 null 字段不进 SET 子句（ResumeParseServiceImpl 里同款处理）。
     */
    private void markParseFailed(Long resumeId, String message) {
        log.warn("简历解析被闸门拦下：resumeId={}, reason={}", resumeId, message);
        LocalDateTime now = LocalDateTime.now();
        resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                .eq(Resume::getId, resumeId)
                .set(Resume::getParseStatus, 2)
                .set(Resume::getErrorMessage, message)
                .set(Resume::getUpdatedAt, now));
    }

    @Override
    public List<Resume> listAllResumes() {
        // 管理端要看全部用户的简历，这里不能带 user_id 过滤。
        // 按 id 兜底排序，避免同一秒创建的多份简历顺序随机。
        return resumeMapper.selectList(new LambdaQueryWrapper<Resume>()
                .orderByDesc(Resume::getCreatedAt)
                .orderByDesc(Resume::getId));
    }

    @Override
    public Map<String, Object> parseSummary() {
        return resumeMapper.parseSummary();
    }

    @Override
    public List<Map<String, Object>> parseStats(int days) {
        return resumeMapper.countByDate(Math.max(1, Math.min(days, 365)));
    }

    private String getStatusText(Integer status) {
        return switch (status) {
            case 0 -> "解析中";
            case 1 -> "成功";
            case 2 -> "失败";
            default -> "未知";
        };
    }
}
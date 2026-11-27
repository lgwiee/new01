package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.smartrecruit.common.enums.ApplicationSource;
import com.smartrecruit.common.enums.ApplicationStatus;
import com.smartrecruit.match.dto.AiApplicationResult;
import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.entity.Application;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.entity.LandedJob;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.mapper.AiJobLandingMapper;
import com.smartrecruit.match.mapper.ApplicationMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.support.BossPostings;
import com.smartrecruit.match.support.GreetingFingerprint;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * T229：AI 找岗<b>发送成功之后</b>，把这次投递落进站内数据 —— 一个事务里做三件事：
 * <ol>
 *   <li><b>岗位落库</b>（方案 A）：队列里的岗位多数不在 {@code job} 表（{@code apply_queue.job_id} 为空），
 *       而投递记录有外键 {@code fk_app_job}，不先落岗位就什么都建不了。只写最小字段集，
 *       判重沿用 T116（链接 → 平台岗位 ID → 唯一键兜底）；</li>
 *   <li><b>回填</b> {@code apply_queue.job_id}：投递列表与 AI 队列的 join
 *       （{@code ApplicationMapper.VIEW_SELECT}）靠它把"AI 投递 · 招呼语已发送"的跳转算出来；</li>
 *   <li><b>upsert 投递记录</b>：{@code status=APPLIED}、{@code source=AI}，幂等。</li>
 * </ol>
 *
 * <p><b>"必须是 SENT"只在这里判一次</b>（{@link #landSent}）。两个调用方 —— {@code send()} 发送成功之后、
 * 以及对账补记接口 —— 都走同一个入口、同一道闸：队列行不是 SENT 就直接拒绝。
 * 所以"发送失败不产生投递记录"不依赖任何一个调用方记得去判。
 *
 * <p><b>为什么事务里没有外部调用</b>：{@code send()} 是先调完采集端、把队列行写成 SENT
 * <b>之后</b>才调这里，事务里只有本地库操作，不会把一次 BOSS 往返包进事务。
 * 这也是这里按 id 重新读一遍队列行的原因：读到的是已经提交的 SENT 行。
 *
 * <p>本类<b>不判断该不该发</b>，也不碰采集端 —— 那是 {@code send()} 的闸门。它只回答
 * "已经发出去了，怎么把这件事记下来"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiApplicationLandingService {

    /** AI 路径写入投递记录时 {@code note} 的固定开头：拼 note 用它开头，覆盖判定也只认它。 */
    public static final String AI_NOTE_PREFIX = "AI 投递：";

    /** {@code job.source} 的取值与采集入库一致（小写 {@code boss}，T116 判重键的前半）。 */
    static final String BOSS_SOURCE = "boss";

    /** {@code job} 表列宽（字符数）。STRICT 模式下超长是 1406，必须先截。 */
    static final int TITLE_MAX = 100;
    static final int COMPANY_MAX = 50;
    static final int CITY_MAX = 20;
    static final int SALARY_MAX = 30;
    /** 备注里岗位标题最多带多少字：note 列 500，给 hash 与固定文案留足余量。 */
    static final int NOTE_TITLE_MAX = 120;
    static final int NOTE_MAX = 500;

    /** 409「24h 已发过」对账时追加在 note 末尾的标记。 */
    static final String ALREADY_SENT_MARK = "；24h内已发过(409对账)";

    /** 队列行没有标题时落库用的占位标题。 */
    static final String UNTITLED_JOB = "未命名岗位";

    private final AiJobLandingMapper landingMapper;
    /** 只用到既有的 {@code selectById} 与 {@code associateJob}（回填 job_id），不新增、不改动它。 */
    private final ApplyQueueMapper queueMapper;
    private final ApplicationMapper applicationMapper;

    // ==================== 入口：校验 + 事务 ====================

    /**
     * 把一条<b>已发送</b>的队列行落成投递记录（幂等）。
     *
     * @param queueId      队列行 id
     * @param alreadySent  true = 409「24 小时内已发过」对账（不是本次发的），note 里要写明
     * @throws IllegalArgumentException 队列行不存在 / 不是本人的 / 状态不是 SENT / 链接不是可识别的 BOSS 职位链接
     */
    @Transactional(rollbackFor = Exception.class)
    public AiLandingResult landSent(Long userId, Long queueId, boolean alreadySent) {
        if (queueId == null) {
            throw new IllegalArgumentException("队列记录 id 不能为空");
        }
        ApplyQueue row = queueMapper.selectById(queueId);
        if (row == null) {
            throw new IllegalArgumentException("队列记录不存在：id=" + queueId);
        }
        if (userId == null || !userId.equals(row.getUserId())) {
            throw new IllegalArgumentException("无权操作他人的投递队列");
        }
        if (!ApplyQueueServiceImpl.SENT.equals(row.getStatus())) {
            throw new IllegalArgumentException("只有已发送的队列记录才能落投递记录（当前状态=" + row.getStatus()
                    + "）；发送失败的记录不产生投递记录");
        }
        return land(row, alreadySent);
    }

    // ==================== ① 岗位 ====================

    private AiLandingResult land(ApplyQueue row, boolean alreadySent) {
        String posting = BossPostings.normalize(row.getJobUrl());
        if (posting == null) {
            throw new IllegalArgumentException("该岗位链接不是可识别的 BOSS 职位链接，无法落库："
                    + fit(row.getJobUrl(), 120));
        }
        String sourceJobId = BossPostings.sourceJobId(posting);

        Long jobId = resolveExistingJob(row, posting, sourceJobId);
        boolean jobCreated = false;
        if (jobId == null) {
            JobRef inserted = insertJob(row, posting, sourceJobId);
            jobId = inserted.id();
            jobCreated = inserted.created();
        }
        if (!jobId.equals(row.getJobId())) {
            queueMapper.associateJob(row.getUserId(), row.getId(), jobId);
            row.setJobId(jobId);
        }

        AiApplicationResult application = upsertApplication(row, jobId, buildNote(row, alreadySent));

        AiLandingResult result = new AiLandingResult();
        result.setJobId(jobId);
        result.setJobCreated(jobCreated);
        result.setApplication(application);
        return result;
    }

    /** 先按"队列行自己挂的岗位"验一遍，再按链接，最后按平台岗位 ID；三步都没有才是真没有。 */
    private Long resolveExistingJob(ApplyQueue row, String posting, String sourceJobId) {
        if (row.getJobId() != null) {
            // 队列行上挂的 job_id 只有在"链接对得上"时才算数：挂错了就不能将错就错，
            // 否则投递记录会落到一个不相干的岗位上。
            JobDetailDTO related = queueMapper.selectLocalJob(row.getJobId());
            if (related != null && posting.equals(BossPostings.normalize(related.getSourceUrl()))) {
                return row.getJobId();
            }
        }
        Long byPosting = landingMapper.findJobIdByPosting(posting);
        if (byPosting != null) {
            return byPosting;
        }
        return sourceJobId == null ? null : landingMapper.findJobIdBySourceJob(BOSS_SOURCE, sourceJobId);
    }

    /** 落库结果：id + 这条岗位是不是本次真正新建的（撞唯一键复用时为 false）。 */
    private record JobRef(Long id, boolean created) {
    }

    private JobRef insertJob(ApplyQueue row, String posting, String sourceJobId) {
        LandedJob job = new LandedJob();
        job.setSource(BOSS_SOURCE);
        job.setSourceUrl(posting);
        job.setSourceJobId(sourceJobId);
        job.setTitle(titleOf(row, sourceJobId));
        job.setCompanyName(fit(row.getCompany(), COMPANY_MAX));
        job.setCity(fit(row.getCity(), CITY_MAX));
        job.setSalaryRange(fit(row.getSalary(), SALARY_MAX));
        // last_seen_at 取发送时间：发送回执证明岗位页当时可达。必须给值 ——
        // job-service 的每日下架扫描把 NULL 也算作候选，留空等于第二天就可能被当成僵尸岗下架。
        job.setLastSeenAt(sentAtOf(row));
        try {
            landingMapper.insertLandedJob(job);
            log.info("T229 岗位落库：queueId={}, jobId={}, sourceJobId={}", row.getId(), job.getId(), sourceJobId);
            return new JobRef(job.getId(), true);
        } catch (DuplicateKeyException e) {
            // 撞 uk_source_jobid：同一个岗位换了带参数的链接进来（T116 治的就是这个）—— 回查复用。
            Long existing = sourceJobId == null ? null : landingMapper.findJobIdBySourceJob(BOSS_SOURCE, sourceJobId);
            if (existing == null) {
                // 撞的不是平台岗位 ID：如实抛给上层，别把一个不知道撞了什么的失败吞成"成功"
                throw e;
            }
            log.info("T229 岗位落库撞唯一键，复用既有岗位：queueId={}, jobId={}", row.getId(), existing);
            return new JobRef(existing, false);
        }
    }

    // ==================== ③ 投递记录（幂等 upsert） ====================

    /**
     * <b>新建</b>：{@code status=APPLIED}、{@code source=AI}、{@code matchId} 为空；
     * {@code applied_at = status_changed_at = created_at = 发送时间}。created_at 也取发送时间的理由：
     * 健康检查把 {@code applied_at < created_at} 判为"投递时间早于创建时间"，而这条记录代表的
     * 本来就是"那个时刻投出去的一次投递"；管理端漏斗的"当日新增"也因此落在真正发送的那天。
     *
     * <p><b>已存在</b>（只更新，不新建）：
     * <ul>
     *   <li>状态只<b>前进</b>不回退：PENDING → APPLIED；已是 VIEWED / 面试中 / offer / 已拒绝 / 已忽略的
     *       一律不动（用户手工推进过的进度不能被一次补记冲掉）；</li>
     *   <li>{@code applied_at} 为空才补成发送时间，已有值不覆盖；</li>
     *   <li>{@code source} 改为 AI（这条投递事实上是经 AI 找岗发出的）；</li>
     *   <li>{@code note} 只在原值为空、或本来就是 AI 写的（以 {@link #AI_NOTE_PREFIX} 开头）时替换，
     *       用户自己填的备注（"3 月 5 日二面"）永远保留。</li>
     * </ul>
     *
     * <p>去重与 {@code ApplicationServiceImpl.createOrFind} 同一套三层：先查 → 插 →
     * 撞 {@code uk_user_job} 再回查。发送与对账补记可能同时打到同一个岗位，
     * 先查会同时通过，只有唯一键能真正串行化；冲突时按"已存在"走更新分支，不冒 500。
     */
    private AiApplicationResult upsertApplication(ApplyQueue row, Long jobId, String note) {
        Long userId = row.getUserId();
        LocalDateTime sentAt = sentAtOf(row);

        Application app;
        boolean created = false;
        List<Application> existing = applicationMapper.selectByUserAndJob(userId, jobId);
        if (existing != null && !existing.isEmpty()) {
            app = existing.get(0);
        } else {
            app = new Application();
            app.setUserId(userId);
            app.setJobId(jobId);
            // matchId 留空：AI 找岗不是从某条匹配记录来的，硬填一个会让"查看匹配"跳到无关页面。
            app.setMatchId(null);
            app.setStatus(ApplicationStatus.APPLIED.getCode());
            app.setSource(ApplicationSource.AI.getCode());
            app.setAppliedAt(sentAt);
            app.setStatusChangedAt(sentAt);
            app.setCreatedAt(sentAt);
            app.setNote(note);
            try {
                applicationMapper.insert(app);
                created = true;
            } catch (DuplicateKeyException e) {
                List<Application> conflicted = applicationMapper.selectByUserAndJob(userId, jobId);
                if (conflicted == null || conflicted.isEmpty()) {
                    // 撞的不是"同用户同岗位"：如实抛给上层，不要误当成"已存在"去更新别人
                    throw e;
                }
                app = conflicted.get(0);
            }
        }

        String statusBefore = null;
        if (!created) {
            statusBefore = app.getStatus();
            // 不做"读整行 → 改 → 整行写回"：这期间用户可能刚把状态推进到面试中、
            // 或改了自己的备注，整行写回会把他的修改盖掉（T231 审查指出）。
            // 改为按列做**带条件的 UPDATE**：条件不成立就不动这一列。
            advanceExisting(app, sentAt, note);
        }

        AiApplicationResult result = new AiApplicationResult();
        result.setApplicationId(app.getId());
        result.setJobId(jobId);
        result.setCreated(created);
        result.setStatusBefore(statusBefore);
        result.setStatus(app.getStatus());
        result.setSource(app.getSource());
        result.setAppliedAt(app.getAppliedAt());
        log.info("T229 投递记录落库：userId={}, jobId={}, applicationId={}, created={}, statusBefore={}",
                userId, jobId, app.getId(), created, statusBefore);
        return result;
    }

    /**
     * 已存在的记录推进到"已投递"：每一列各自带前置条件更新。
     *
     * <ul>
     *   <li>status：只在<b>当前仍是待投递</b>时推进（用户已推进过的进度不回退）；</li>
     *   <li>applied_at：只在为空时补；</li>
     *   <li>note：只覆盖空白的或 AI 自己写的那条（用户手写的备注永远不动）；</li>
     *   <li>source：标记为 AI 投递（这条事实来自发送，不取决于用户后来改了什么）。</li>
     * </ul>
     *
     * <p>每一条 UPDATE 都把前置条件写进 WHERE，所以并发下不会"先读后写"互相覆盖；
     * 同时用返回的行数回填结果对象，让调用方看到的是**数据库里实际发生的事**。
     */
    private void advanceExisting(Application app, LocalDateTime sentAt, String note) {
        Long id = app.getId();
        Long userId = app.getUserId();

        ApplicationStatus current = ApplicationStatus.of(app.getStatus());
        boolean canAdvance = current == ApplicationStatus.PENDING;
        String newStatus = canAdvance ? ApplicationStatus.APPLIED.getCode() : app.getStatus();
        // 库里是非法状态值时不碰 status —— 健康检查会把它挑出来，这里不猜它"应该是"什么。

        if (canAdvance) {
            int rows = applicationMapper.update(null, new UpdateWrapper<Application>()
                    .eq("id", id)
                    .eq("user_id", userId)
                    .eq("status", ApplicationStatus.PENDING.getCode())
                    .set("status", newStatus)
                    .set("status_changed_at", sentAt));
            if (rows == 0) {
                // 期间用户已经推进过状态：以库里的为准，不回退也不覆盖
                log.info("T229 投递记录状态已被并发推进，跳过推进：applicationId={}", id);
            }
        }
        if (app.getAppliedAt() == null) {
            applicationMapper.update(null, new UpdateWrapper<Application>()
                    .eq("id", id)
                    .isNull("applied_at")
                    .set("applied_at", sentAt));
        }
        boolean noteWritable = app.getNote() == null || app.getNote().isBlank()
                || app.getNote().startsWith(AI_NOTE_PREFIX);
        if (noteWritable) {
            String newNote = withStickyMark(app.getNote(), note);
            UpdateWrapper<Application> wrapper = new UpdateWrapper<Application>()
                    .eq("id", id)
                    .set("note", newNote);
            if (!newNote.equals(app.getNote())) {
                // "只增不减"的 409 标记要求覆盖，其余情况只在备注仍可写时写
                wrapper.and(w -> w.isNull("note")
                        .or().eq("note", "")
                        .or().likeRight("note", AI_NOTE_PREFIX));
            }
            applicationMapper.update(null, wrapper);
        }
        if (!ApplicationSource.AI.getCode().equals(app.getSource())) {
            applicationMapper.update(null, new UpdateWrapper<Application>()
                    .eq("id", id)
                    .set("source", ApplicationSource.AI.getCode()));
        }

        // 回填结果：优先用库里的最新值（并发场景下这才是"实际落成什么样"）；
        // 单测里 mapper 是替身、回查为 null 时退回到"按条件判断出来的意图值"，
        // 这样结果对象在两种环境下都自洽，不需要测试去模拟一次真实回查。
        Application fresh = applicationMapper.selectById(id);
        if (fresh != null) {
            app.setStatus(fresh.getStatus());
            app.setAppliedAt(fresh.getAppliedAt());
            app.setSource(fresh.getSource());
            app.setNote(fresh.getNote());
        } else {
            app.setStatus(newStatus);
            if (canAdvance) {
                app.setStatusChangedAt(sentAt);
            }
            app.setAppliedAt(app.getAppliedAt() == null ? sentAt : app.getAppliedAt());
            app.setSource(ApplicationSource.AI.getCode());
            if (noteWritable) {
                app.setNote(withStickyMark(app.getNote(), note));
            }
        }
    }

    /**
     * 409 标记只增不减：首次落库若写的是"24h 内已发过"，之后的对账补记
     * （它并不知道当时是不是 409，固定按 {@code alreadySent=false} 调）不能把这个事实抹掉 ——
     * 否则同一条记录每对账一次，note 就在两种写法之间翻一次。
     */
    private static String withStickyMark(String oldNote, String newNote) {
        boolean had = oldNote != null && oldNote.contains(ALREADY_SENT_MARK);
        return had && !newNote.contains(ALREADY_SENT_MARK) ? newNote + ALREADY_SENT_MARK : newNote;
    }

    // ==================== ② 备注 ====================

    /**
     * 指纹从<b>库里存的 greeting</b> 现算，而不是用发送请求体带过来的那一份。
     * 这样"发送时自动落库"与"事后对账补记"两条路径写出的 note 逐字节相同 ——
     * 否则重复对账时 note 每次都不一样，幂等就只剩一句空话。
     */
    static String buildNote(ApplyQueue row, boolean alreadySent) {
        String title = row.getTitle() == null || row.getTitle().isBlank() ? "岗位" : row.getTitle().trim();
        String note = AI_NOTE_PREFIX + fit(title, NOTE_TITLE_MAX)
                + "；queue=" + row.getId()
                + "；greetingHash=" + GreetingFingerprint.sha256Hex(row.getGreeting());
        return fit(note + (alreadySent ? ALREADY_SENT_MARK : ""), NOTE_MAX);
    }

    /** 发送时间；为空（回执没带、或库里的 sent_at 为空）时按"现在"记 —— 宁可不精确，也不凭空编一个更早的时刻。 */
    private static LocalDateTime sentAtOf(ApplyQueue row) {
        return row.getSentAt() == null ? LocalDateTime.now() : row.getSentAt();
    }

    // ==================== 工具 ====================

    /**
     * 按码点截断到 {@code max} 个字符（列宽按字符计，不按 UTF-16 单元计）。
     * 按单元硬切会切在代理对中间，产生非法字符让 INSERT 直接失败。
     */
    static String fit(String value, int max) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (v.isEmpty()) {
            return null;
        }
        int points = v.codePointCount(0, v.length());
        return points <= max ? v : v.substring(0, v.offsetByCodePoints(0, max));
    }

    /**
     * {@code job.title} 是 NOT NULL：队列里的标题缺了也不能让整次落库失败。
     * 用平台岗位 ID 兜底而不是编一个名字 —— 至少还能在平台上按 ID 找到它是哪一条。
     */
    static String titleOf(ApplyQueue row, String sourceJobId) {
        String title = fit(row.getTitle(), TITLE_MAX);
        if (title != null) {
            return title;
        }
        return sourceJobId == null ? UNTITLED_JOB : UNTITLED_JOB + " " + sourceJobId;
    }
}

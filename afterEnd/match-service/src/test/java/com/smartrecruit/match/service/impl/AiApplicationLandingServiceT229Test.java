package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.smartrecruit.match.entity.Application;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.entity.LandedJob;
import com.smartrecruit.match.dto.AiApplicationResult;
import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.mapper.AiJobLandingMapper;
import com.smartrecruit.match.mapper.ApplicationMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.support.GreetingFingerprint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T229：AI 找岗发送成功后的落库。夹具直接用本单那条真实数据
 * （队列 id=21，甲骨易，job_id 为空）—— 这里钉的是"外部岗位也能落成一条已投递记录"，
 * 真库行为（唯一键、列宽、时区）在交付报告里用真机验。
 */
@ExtendWith(MockitoExtension.class)
class AiApplicationLandingServiceT229Test {

    private static final long USER_ID = 5L;
    private static final long QUEUE_ID = 21L;
    private static final long NEW_JOB_ID = 2275L;
    private static final LocalDateTime SENT_AT = LocalDateTime.of(2026, 11, 27, 8, 50, 25);
    private static final String POSTING = "https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html";
    private static final String SOURCE_JOB_ID = "db2c36086450a93c0nxy0tq8EFpY";
    private static final String GREETING = "您好，我是长沙本地人，对方言比较熟悉，看到岗位是湖南方言 AI 标注实习，"
            + "想了解一下具体的工作内容和时间安排，方便的话可以聊聊，谢谢。";

    @Mock private AiJobLandingMapper landingMapper;
    @Mock private ApplyQueueMapper queueMapper;
    @Mock private ApplicationMapper applicationMapper;

    private AiApplicationLandingService service;

    @BeforeEach
    void setUp() {
        service = new AiApplicationLandingService(landingMapper, queueMapper, applicationMapper);
    }

    /** 与库里 id=21 那一行逐字段一致。 */
    private static ApplyQueue sentRow() {
        ApplyQueue row = new ApplyQueue();
        row.setId(QUEUE_ID);
        row.setUserId(USER_ID);
        row.setStatus(ApplyQueueServiceImpl.SENT);
        row.setSentAt(SENT_AT);
        row.setJobId(null);
        row.setJobUrl(POSTING);
        row.setTitle("湖南方言AI标注-实习");
        row.setCompany("甲骨易");
        row.setCity("长沙");
        row.setSalary("100-110元/天");
        row.setGreeting(GREETING);
        return row;
    }

    private void givenQueueRow(ApplyQueue row) {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
    }

    /** 库里既没有这个链接、也没有这个平台岗位 ID。 */
    private void givenNoJobInCatalog() {
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(null);
        when(landingMapper.findJobIdBySourceJob(AiApplicationLandingService.BOSS_SOURCE, SOURCE_JOB_ID))
                .thenReturn(null);
    }

    private void givenInsertAssignsJobId() {
        doAnswer(call -> {
            ((LandedJob) call.getArgument(0)).setId(NEW_JOB_ID);
            return 1;
        }).when(landingMapper).insertLandedJob(any(LandedJob.class));
    }

    private void givenNoApplicationYet() {
        when(applicationMapper.selectByUserAndJob(USER_ID, NEW_JOB_ID)).thenReturn(List.of());
        doAnswer(call -> {
            ((Application) call.getArgument(0)).setId(25L);
            return 1;
        }).when(applicationMapper).insert(any(Application.class));
    }

    // ==================== 主线：id=21 那条 ====================

    @Test
    @DisplayName("外部岗位（job_id 为空）发送成功 → 落进 job 表 + 回填队列 + 新建一条 已投递/AI 的投递记录")
    void landsExternalJobThenCreatesAppliedRecord() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        givenNoJobInCatalog();
        givenInsertAssignsJobId();
        givenNoApplicationYet();

        AiLandingResult result = service.landSent(USER_ID, QUEUE_ID, false);

        assertThat(result.isJobCreated()).isTrue();
        assertThat(result.getJobId()).isEqualTo(NEW_JOB_ID);
        AiApplicationResult app = result.getApplication();
        assertThat(app.isCreated()).isTrue();
        assertThat(app.getApplicationId()).isEqualTo(25L);
        assertThat(app.getStatusBefore()).isNull();
        assertThat(app.getStatus()).isEqualTo("APPLIED");
        assertThat(app.getSource()).isEqualTo("AI");

        // ① 岗位：最小字段集，source 与采集入库同口径，last_seen_at 取发送时间
        ArgumentCaptor<LandedJob> job = ArgumentCaptor.forClass(LandedJob.class);
        verify(landingMapper).insertLandedJob(job.capture());
        assertThat(job.getValue().getSource()).isEqualTo("boss");
        assertThat(job.getValue().getSourceUrl()).isEqualTo(POSTING);
        assertThat(job.getValue().getSourceJobId()).isEqualTo(SOURCE_JOB_ID);
        assertThat(job.getValue().getTitle()).isEqualTo("湖南方言AI标注-实习");
        assertThat(job.getValue().getCompanyName()).isEqualTo("甲骨易");
        assertThat(job.getValue().getCity()).isEqualTo("长沙");
        assertThat(job.getValue().getSalaryRange()).isEqualTo("100-110元/天");
        assertThat(job.getValue().getLastSeenAt()).isEqualTo(SENT_AT);

        // ② 回填队列 job_id（投递列表 ↔ AI 队列的跳转靠它）
        verify(queueMapper).associateJob(USER_ID, QUEUE_ID, NEW_JOB_ID);
        assertThat(row.getJobId()).isEqualTo(NEW_JOB_ID);

        // ③ 投递记录
        ArgumentCaptor<Application> inserted = ArgumentCaptor.forClass(Application.class);
        verify(applicationMapper).insert(inserted.capture());
        Application saved = inserted.getValue();
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getJobId()).isEqualTo(NEW_JOB_ID);
        assertThat(saved.getMatchId()).isNull();
        assertThat(saved.getStatus()).isEqualTo("APPLIED");
        assertThat(saved.getSource()).isEqualTo("AI");
        assertThat(saved.getAppliedAt()).isEqualTo(SENT_AT);
        assertThat(saved.getStatusChangedAt()).isEqualTo(SENT_AT);
        assertThat(saved.getCreatedAt()).isEqualTo(SENT_AT);
        assertThat(saved.getNote()).isEqualTo("AI 投递：湖南方言AI标注-实习；queue=21；greetingHash="
                + GreetingFingerprint.sha256Hex(GREETING));
    }

    @Test
    @DisplayName("重复调用（再对一次账）→ 不新建岗位、不新建投递记录，只更新那一条")
    void replayUpdatesTheSameRecordInsteadOfInsertingAgain() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(NEW_JOB_ID);
        Application existing = new Application();
        existing.setId(25L);
        existing.setUserId(USER_ID);
        existing.setJobId(NEW_JOB_ID);
        existing.setStatus("APPLIED");
        existing.setSource("AI");
        existing.setAppliedAt(SENT_AT);
        existing.setStatusChangedAt(SENT_AT);
        existing.setCreatedAt(SENT_AT);
        existing.setNote("AI 投递：湖南方言AI标注-实习；queue=21；greetingHash="
                + GreetingFingerprint.sha256Hex(GREETING));
        when(applicationMapper.selectByUserAndJob(USER_ID, NEW_JOB_ID)).thenReturn(List.of(existing));

        AiLandingResult result = service.landSent(USER_ID, QUEUE_ID, false);

        assertThat(result.isJobCreated()).isFalse();
        assertThat(result.getJobId()).isEqualTo(NEW_JOB_ID);
        assertThat(result.getApplication().isCreated()).isFalse();
        assertThat(result.getApplication().getStatusBefore()).isEqualTo("APPLIED");

        verify(landingMapper, never()).insertLandedJob(any());
        verify(applicationMapper, never()).insert(any(Application.class));
        // 重复对账不改变任何事实：没有插入，也没有把状态往回改（列级更新的 WHERE 已含前置条件）
        verify(applicationMapper, never()).updateById(any(Application.class));
        assertThat(result.getApplication().getStatus()).isEqualTo("APPLIED");
        assertThat(result.getApplication().getAppliedAt()).isEqualTo(SENT_AT);
        assertThat(result.getApplication().getSource()).isEqualTo("AI");
    }

    // ==================== 闸门：不是 SENT 不落 ====================

    @Test
    @DisplayName("发送失败的行（id=20 那种）→ 拒绝落库，岗位与投递记录一个都不写")
    void failedRowIsRejectedAndNothingIsWritten() {
        ApplyQueue row = sentRow();
        row.setStatus(ApplyQueueServiceImpl.FAILED);
        row.setSentAt(null);
        row.setFailReason("发送结果待核实");
        givenQueueRow(row);

        assertThatThrownBy(() -> service.landSent(USER_ID, QUEUE_ID, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("FAILED")
                .hasMessageContaining("发送失败");

        verifyNoInteractions(landingMapper, applicationMapper);
    }

    @Test
    @DisplayName("还没发送的行（PENDING / APPROVED）同样拒绝")
    void unsentRowsAreRejected() {
        for (String status : List.of(ApplyQueueServiceImpl.PENDING, ApplyQueueServiceImpl.APPROVED)) {
            ApplyQueue row = sentRow();
            row.setStatus(status);
            givenQueueRow(row);

            assertThatThrownBy(() -> service.landSent(USER_ID, QUEUE_ID, false))
                    .as("status=%s", status)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("只有已发送");
        }
        verifyNoInteractions(landingMapper, applicationMapper);
    }

    @Test
    @DisplayName("别人的队列行 → 拒绝（身份只来自 token，不能替别人落记录）")
    void anotherUsersRowIsRejected() {
        givenQueueRow(sentRow());

        assertThatThrownBy(() -> service.landSent(999L, QUEUE_ID, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无权操作");

        verifyNoInteractions(landingMapper, applicationMapper);
    }

    @Test
    @DisplayName("不是可识别的 BOSS 职位链接 → 无法落岗位，如实拒绝")
    void unrecognizableLinkIsRejected() {
        ApplyQueue row = sentRow();
        row.setJobUrl("synthetic:0f0f0f0f-0000-0000-0000-000000000000");
        givenQueueRow(row);

        assertThatThrownBy(() -> service.landSent(USER_ID, QUEUE_ID, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BOSS 职位链接");

        verifyNoInteractions(landingMapper, applicationMapper);
    }

    // ==================== 岗位判重（沿用 T116） ====================

    @Test
    @DisplayName("库里已有同一链接的岗位 → 复用，不重复落")
    void reusesJobAlreadyInCatalogByPosting() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3001L);
        when(applicationMapper.selectByUserAndJob(USER_ID, 3001L)).thenReturn(List.of());

        AiLandingResult result = service.landSent(USER_ID, QUEUE_ID, false);

        assertThat(result.getJobId()).isEqualTo(3001L);
        assertThat(result.isJobCreated()).isFalse();
        verify(landingMapper, never()).insertLandedJob(any());
        verify(landingMapper, never()).findJobIdBySourceJob(anyString(), anyString());
        verify(queueMapper).associateJob(USER_ID, QUEUE_ID, 3001L);
    }

    @Test
    @DisplayName("链接带了追踪参数、库里是另一个写法 → 按平台岗位 ID（T116）命中同一岗位")
    void fallsBackToSourceJobIdWhenUrlDiffers() {
        ApplyQueue row = sentRow();
        row.setJobUrl(POSTING + "?ka=search_list_1&query=java");
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(null);
        when(landingMapper.findJobIdBySourceJob("boss", SOURCE_JOB_ID)).thenReturn(3002L);

        assertThat(service.landSent(USER_ID, QUEUE_ID, false).getJobId()).isEqualTo(3002L);

        verify(landingMapper, never()).insertLandedJob(any());
    }

    @Test
    @DisplayName("插入撞唯一键 → 回查平台岗位 ID 复用既有岗位，不冒 500")
    void duplicateKeyOnInsertFallsBackToExistingJob() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(null);
        // 落库前按平台岗位 ID 查：没有（库里是另一个带参数的写法）；插入撞唯一键之后再查，才出现。
        // 两次必须给不同的值 —— 否则第一次查找就命中，根本走不到插入，这个用例就是空转的。
        when(landingMapper.findJobIdBySourceJob("boss", SOURCE_JOB_ID)).thenReturn(null).thenReturn(3003L);
        doThrow(new DuplicateKeyException("uk_source_jobid"))
                .when(landingMapper).insertLandedJob(any(LandedJob.class));
        when(applicationMapper.selectByUserAndJob(USER_ID, 3003L)).thenReturn(List.of());

        AiLandingResult result = service.landSent(USER_ID, QUEUE_ID, false);

        verify(landingMapper).insertLandedJob(any(LandedJob.class));   // 确实试过插入
        assertThat(result.getJobId()).isEqualTo(3003L);
        assertThat(result.isJobCreated()).isFalse();
    }

    @Test
    @DisplayName("撞的唯一键不是平台岗位 ID（抽不出 ID 时）→ 如实抛出，不吞成成功")
    void duplicateKeyWithoutSourceJobIdIsRethrown() {
        ApplyQueue row = sentRow();
        row.setJobUrl("https://www.zhipin.com/job_detail/abc.html");
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting("https://www.zhipin.com/job_detail/abc.html")).thenReturn(null);
        doThrow(new DuplicateKeyException("uk_source_jobid"))
                .when(landingMapper).insertLandedJob(any(LandedJob.class));

        assertThatThrownBy(() -> service.landSent(USER_ID, QUEUE_ID, false))
                .isInstanceOf(DuplicateKeyException.class);

        verifyNoInteractions(applicationMapper);
        verify(queueMapper, never()).associateJob(anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("队列行上已挂着 job_id、但链接对不上 → 不将错就错，以链接为准")
    void staleJobIdOnQueueRowIsNotTrusted() {
        ApplyQueue row = sentRow();
        row.setJobId(777L);
        givenQueueRow(row);
        when(queueMapper.selectLocalJob(777L)).thenReturn(null);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3004L);
        when(applicationMapper.selectByUserAndJob(USER_ID, 3004L)).thenReturn(List.of());

        assertThat(service.landSent(USER_ID, QUEUE_ID, false).getJobId()).isEqualTo(3004L);

        verify(queueMapper).associateJob(USER_ID, QUEUE_ID, 3004L);
    }

    // ==================== 列宽 / NOT NULL ====================

    @Test
    @DisplayName("队列里的字段比 job 表的列宽长 → 按码点截断，不切坏代理对")
    void overlongFieldsAreTruncatedByCodePoints() {
        ApplyQueue row = sentRow();
        row.setTitle("a".repeat(99) + "😀" + "b".repeat(10));   // 110 个码点
        row.setCompany("很".repeat(60));
        row.setCity("市".repeat(25));
        row.setSalary("9".repeat(40));
        givenQueueRow(row);
        givenNoJobInCatalog();
        givenInsertAssignsJobId();
        givenNoApplicationYet();

        service.landSent(USER_ID, QUEUE_ID, false);

        ArgumentCaptor<LandedJob> job = ArgumentCaptor.forClass(LandedJob.class);
        verify(landingMapper).insertLandedJob(job.capture());
        LandedJob saved = job.getValue();
        assertThat(saved.getTitle().codePointCount(0, saved.getTitle().length())).isEqualTo(100);
        // 第 100 个码点是完整的 😀，而不是被切成两半的高位代理
        assertThat(Character.isHighSurrogate(saved.getTitle().charAt(saved.getTitle().length() - 1))).isFalse();
        assertThat(saved.getTitle().endsWith("😀")).isTrue();
        assertThat(saved.getCompanyName()).hasSize(50);
        assertThat(saved.getCity()).hasSize(20);
        assertThat(saved.getSalaryRange()).hasSize(30);
    }

    @Test
    @DisplayName("标题为空时 job.title（NOT NULL）用平台岗位 ID 兜底，不让整次落库失败")
    void blankTitleFallsBackToSourceJobId() {
        ApplyQueue row = sentRow();
        row.setTitle("  ");
        givenQueueRow(row);
        givenNoJobInCatalog();
        givenInsertAssignsJobId();
        givenNoApplicationYet();

        service.landSent(USER_ID, QUEUE_ID, false);

        ArgumentCaptor<LandedJob> job = ArgumentCaptor.forClass(LandedJob.class);
        verify(landingMapper).insertLandedJob(job.capture());
        assertThat(job.getValue().getTitle()).isEqualTo("未命名岗位 " + SOURCE_JOB_ID);
    }

    // ==================== 已有投递记录：只前进不回退 ====================

    @Test
    @DisplayName("已有一条「待投递」→ 推进为「已投递」，不新建第二条")
    void existingPendingRecordIsAdvancedToApplied() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3001L);
        Application existing = new Application();
        existing.setId(9L);
        existing.setUserId(USER_ID);
        existing.setJobId(3001L);
        existing.setStatus("PENDING");
        existing.setSource("MANUAL");
        existing.setAppliedAt(null);
        existing.setNote(null);
        when(applicationMapper.selectByUserAndJob(USER_ID, 3001L)).thenReturn(List.of(existing));

        AiLandingResult result = service.landSent(USER_ID, QUEUE_ID, false);

        assertThat(result.getApplication().isCreated()).isFalse();
        assertThat(result.getApplication().getStatusBefore()).isEqualTo("PENDING");
        assertThat(result.getApplication().getStatus()).isEqualTo("APPLIED");
        assertThat(result.getApplication().getAppliedAt()).isEqualTo(SENT_AT);
        assertThat(result.getApplication().getSource()).isEqualTo("AI");
        // 已存在记录走的是**列级条件更新**（带 WHERE 前置条件），不再整行写回
        verify(applicationMapper, atLeastOnce()).update(any(), any(UpdateWrapper.class));
        verify(applicationMapper, never()).updateById(any(Application.class));
        verify(applicationMapper, never()).insert(any(Application.class));
    }

    @Test
    @DisplayName("用户已手工推进过（已查看）并写了面试备注 → 状态不回退、备注不覆盖")
    void existingProgressAndUserNoteAreNeverOverwritten() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3001L);
        LocalDateTime earlier = SENT_AT.minusDays(2);
        Application existing = new Application();
        existing.setId(10L);
        existing.setUserId(USER_ID);
        existing.setJobId(3001L);
        existing.setStatus("VIEWED");
        existing.setSource("RECOMMEND");
        existing.setAppliedAt(earlier);
        existing.setStatusChangedAt(SENT_AT.minusHours(1));
        existing.setNote("3 月 5 日二面");
        when(applicationMapper.selectByUserAndJob(USER_ID, 3001L)).thenReturn(List.of(existing));

        AiLandingResult result = service.landSent(USER_ID, QUEUE_ID, false);

        assertThat(result.getApplication().getStatusBefore()).isEqualTo("VIEWED");
        assertThat(existing.getStatus()).isEqualTo("VIEWED");
        assertThat(existing.getStatusChangedAt()).isEqualTo(SENT_AT.minusHours(1));
        assertThat(existing.getAppliedAt()).isEqualTo(earlier);          // 已有值不覆盖
        assertThat(existing.getNote()).isEqualTo("3 月 5 日二面");      // 用户写的备注保留
        assertThat(existing.getSource()).isEqualTo("AI");              // 投递事实归 AI
    }

    @Test
    @DisplayName("终态（已拒绝 / 已忽略）同样不回退")
    void terminalStatusIsNotRevived() {
        for (String terminal : List.of("REJECTED", "IGNORED", "OFFER")) {
            ApplyQueue row = sentRow();
            givenQueueRow(row);
            when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3001L);
            Application existing = new Application();
            existing.setId(11L);
            existing.setUserId(USER_ID);
            existing.setJobId(3001L);
            existing.setStatus(terminal);
            existing.setAppliedAt(SENT_AT.minusDays(1));
            when(applicationMapper.selectByUserAndJob(USER_ID, 3001L)).thenReturn(List.of(existing));

            service.landSent(USER_ID, QUEUE_ID, false);

            assertThat(existing.getStatus()).as("%s", terminal).isEqualTo(terminal);
        }
    }

    @Test
    @DisplayName("并发撞 uk_user_job → 回查那一条走更新，不冒 500")
    void duplicateKeyOnApplicationInsertFallsBackToUpdate() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3001L);
        Application existing = new Application();
        existing.setId(12L);
        existing.setUserId(USER_ID);
        existing.setJobId(3001L);
        existing.setStatus("APPLIED");
        existing.setAppliedAt(SENT_AT);
        // 先查是空的（并发窗口），插入时被唯一键拦下，再查才出现
        when(applicationMapper.selectByUserAndJob(USER_ID, 3001L))
                .thenReturn(List.of())
                .thenReturn(List.of(existing));
        doThrow(new DuplicateKeyException("uk_user_job")).when(applicationMapper).insert(any(Application.class));

        AiLandingResult result = service.landSent(USER_ID, QUEUE_ID, false);

        assertThat(result.getApplication().isCreated()).isFalse();
        assertThat(result.getApplication().getApplicationId()).isEqualTo(12L);
        verify(applicationMapper, atLeastOnce()).update(any(), any(UpdateWrapper.class));
        verify(applicationMapper, never()).updateById(any(Application.class));
    }

    // ==================== 备注 / 时间 ====================

    @Test
    @DisplayName("409「24h 已发过」对账 → 备注里写明；其余字段与真实发送完全一致")
    void alreadySentReconcileIsMarkedInNote() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3001L);
        when(applicationMapper.selectByUserAndJob(USER_ID, 3001L)).thenReturn(List.of());

        service.landSent(USER_ID, QUEUE_ID, true);

        ArgumentCaptor<Application> inserted = ArgumentCaptor.forClass(Application.class);
        verify(applicationMapper).insert(inserted.capture());
        assertThat(inserted.getValue().getStatus()).isEqualTo("APPLIED");
        assertThat(inserted.getValue().getSource()).isEqualTo("AI");
        assertThat(inserted.getValue().getAppliedAt()).isEqualTo(SENT_AT);
        assertThat(inserted.getValue().getNote())
                .startsWith("AI 投递：湖南方言AI标注-实习；queue=21；greetingHash=")
                .endsWith(AiApplicationLandingService.ALREADY_SENT_MARK);
    }

    @Test
    @DisplayName("首次是 409 对账落下的记录，之后按普通对账重放 → 409 标记不被抹掉（note 逐字节不变）")
    void alreadySentMarkSurvivesLaterReplay() {
        ApplyQueue row = sentRow();
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3001L);
        String firstNote = AiApplicationLandingService.buildNote(row, true);
        Application existing = new Application();
        existing.setId(13L);
        existing.setUserId(USER_ID);
        existing.setJobId(3001L);
        existing.setStatus("APPLIED");
        existing.setSource("AI");
        existing.setAppliedAt(SENT_AT);
        existing.setNote(firstNote);
        when(applicationMapper.selectByUserAndJob(USER_ID, 3001L)).thenReturn(List.of(existing));

        service.landSent(USER_ID, QUEUE_ID, false);

        assertThat(existing.getNote()).isEqualTo(firstNote);
    }

    @Test
    @DisplayName("备注不会超过 note 列的 500 字")
    void noteNeverExceedsColumnWidth() {
        ApplyQueue row = sentRow();
        row.setTitle("很".repeat(400));
        assertThat(AiApplicationLandingService.buildNote(row, true).length())
                .isLessThanOrEqualTo(AiApplicationLandingService.NOTE_MAX);

        verifyNoInteractions(landingMapper, queueMapper, applicationMapper);
    }

    @Test
    @DisplayName("发送时间缺失 → 三个时间都按现在记，且三者相同（不会出现时间线倒置）")
    void missingSentAtFallsBackToNow() {
        ApplyQueue row = sentRow();
        row.setSentAt(null);
        givenQueueRow(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(3001L);
        when(applicationMapper.selectByUserAndJob(USER_ID, 3001L)).thenReturn(List.of());
        LocalDateTime before = LocalDateTime.now();

        service.landSent(USER_ID, QUEUE_ID, false);

        ArgumentCaptor<Application> inserted = ArgumentCaptor.forClass(Application.class);
        verify(applicationMapper).insert(inserted.capture());
        Application saved = inserted.getValue();
        assertThat(saved.getAppliedAt()).isNotNull();
        assertThat(saved.getStatusChangedAt()).isEqualTo(saved.getAppliedAt());
        assertThat(saved.getCreatedAt()).isEqualTo(saved.getAppliedAt());
        assertThat(saved.getAppliedAt()).isAfterOrEqualTo(before);
    }
}

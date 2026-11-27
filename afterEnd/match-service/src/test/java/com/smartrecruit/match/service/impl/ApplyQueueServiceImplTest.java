package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.client.CollectorJobItem;
import com.smartrecruit.match.dto.ApplyQueuePage;
import com.smartrecruit.match.dto.ApplyQueueSearchRequest;
import com.smartrecruit.match.dto.ApplyQueueSendRequest;
import com.smartrecruit.match.dto.ApplyQueueStatusRequest;
import com.smartrecruit.match.dto.ApplyQueueView;
import com.smartrecruit.match.dto.ApplicationView;
import com.smartrecruit.match.dto.ApplicationCreateRequest;
import com.smartrecruit.match.dto.GreetingDraftResponse;
import com.smartrecruit.match.entity.ApplyActionLog;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.idempotency.ConfirmTokenService;
import com.smartrecruit.match.mapper.ApplyActionLogMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.service.GreetingDraftService;
import com.smartrecruit.match.service.ApplicationService;
import com.smartrecruit.match.support.GreetingFingerprint;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T221 的关键闸门单测。
 *
 * <p>故意不连数据库、不连采集端 —— 这里钉的是"没有确认就不能发""失败不重试"
 * 这类行为契约，真机发送留给 DSH 起好采集端后端到端验。
 */
@ExtendWith(MockitoExtension.class)
class ApplyQueueServiceImplTest {

    private static final Long USER_ID = 42L;
    private static final Long QUEUE_ID = 7L;
    /** 48 位 hex，仅测试用；生产读环境变量 TSG_APPLY_TOKEN_SECRET。 */
    private static final String TEST_SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef";

    @Mock private ApplyQueueMapper queueMapper;
    @Mock private ApplyActionLogMapper actionLogMapper;
    @Mock private ScoringDataMapper scoringDataMapper;
    @Mock private GreetingDraftService greetingDraftService;
    @Mock private CollectorApplyClient collector;
    @Mock private ApplicationService applicationService;

    private ConfirmTokenService tokens;
    private ApplyQueueServiceImpl service;

    @BeforeEach
    void setUp() {
        tokens = new ConfirmTokenService(TEST_SECRET);
        service = new ApplyQueueServiceImpl(queueMapper, actionLogMapper, scoringDataMapper,
                greetingDraftService, collector, tokens, applicationService);
    }

    private ApplyQueue approvedRow() {
        ApplyQueue row = new ApplyQueue();
        row.setId(QUEUE_ID);
        row.setUserId(USER_ID);
        row.setStatus(ApplyQueueServiceImpl.APPROVED);
        row.setGreeting("你好，我对这个岗位很感兴趣。");
        row.setJobUrl("https://www.zhipin.com/job_detail/abc.html");
        row.setTitle("Java 开发");
        row.setScore(82);
        row.setReason("技能=32/40;薪资=20/20;城市=20/20;标题=10/20|命中 Java");
        return row;
    }

    @Test
    void addsTheSelectedLocalJobWithoutSearchingOrSending() {
        JobDetailDTO job = job("https://www.zhipin.com/job_detail/abc.html?track=fixture");
        when(queueMapper.selectLocalJob(21L)).thenReturn(job);
        doAnswer(call -> {
            ApplyQueue row = call.getArgument(0);
            row.setId(QUEUE_ID);
            assertThat(row.getJobId()).isEqualTo(21L);
            assertThat(row.getStatus()).isEqualTo("PENDING");
            assertThat(row.getJobUrl()).isEqualTo("https://www.zhipin.com/job_detail/abc.html");
            return 1;
        }).when(queueMapper).insert(any(ApplyQueue.class));

        assertThat(service.addJob(USER_ID, 21L, null).getId()).isEqualTo(QUEUE_ID);
        verifyNoInteractions(collector, applicationService);
    }

    @Test
    void reusesTheExistingSamePostingAndKeepsItsStatus() {
        ApplyQueue queued = approvedRow();
        queued.setJobId(21L);
        when(queueMapper.selectLocalJob(21L)).thenReturn(job(queued.getJobUrl()));
        when(queueMapper.findByPosting(USER_ID, queued.getJobUrl())).thenReturn(queued);

        assertThat(service.addJob(USER_ID, 21L, null).getStatus()).isEqualTo("APPROVED");
        verify(queueMapper, never()).insert(any(ApplyQueue.class));
        verifyNoInteractions(collector, applicationService);
    }

    @Test
    void refusesToUseAnotherUsersResumeForTheDraft() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());

        assertThatThrownBy(() -> service.draft(USER_ID, "fixture", QUEUE_ID, 35L))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("简历");
        verifyNoInteractions(greetingDraftService, collector);
    }

    @Test
    void usesTheResumeFromTheCurrentMatch() {
        ApplyQueue queued = approvedRow();
        queued.setJobId(21L);
        ResumeDTO resume = new ResumeDTO();
        resume.setId(35L);
        GreetingDraftResponse draft = new GreetingDraftResponse();
        draft.setText("你好，我有 Java 开发经验。");
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(queued);
        when(queueMapper.selectLocalJob(21L)).thenReturn(job(queued.getJobUrl()));
        when(queueMapper.selectOwnedResume(USER_ID, 35L)).thenReturn(resume);
        when(greetingDraftService.draft("fixture", resume, 21L)).thenReturn(draft);

        assertThat(service.draft(USER_ID, "fixture", QUEUE_ID, 35L).getGreeting()).isEqualTo(draft.getText());
        verify(queueMapper, never()).selectLatestResumeByUserId(USER_ID);
        verifyNoInteractions(collector);
    }

    @Test
    void trackUsesOnlyTheVerifiedPostingAndDoesNotInventApplicationStatus() {
        ApplyQueue queued = approvedRow();
        queued.setJobId(21L);
        queued.setStatus("SENT");
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(queued);
        when(queueMapper.selectLocalJob(21L)).thenReturn(job(queued.getJobUrl()));
        when(applicationService.track(eq(USER_ID), any(ApplicationCreateRequest.class))).thenReturn(new ApplicationView());

        service.track(USER_ID, QUEUE_ID, null);

        var request = ArgumentCaptor.forClass(ApplicationCreateRequest.class);
        verify(applicationService).track(eq(USER_ID), request.capture());
        assertThat(request.getValue().getJobId()).isEqualTo(21L);
        assertThat(request.getValue().getStatus()).isNull();
        verifyNoInteractions(collector);
    }

    @Test
    void legacyQueueRecordCanBeLinkedOnceItsPostingIsInTheCatalog() {
        ApplyQueue queued = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(queued);
        when(queueMapper.findLocalJobId(queued.getJobUrl())).thenReturn(21L);

        assertThat(service.get(USER_ID, QUEUE_ID).getJobId()).isEqualTo(21L);
        service.track(USER_ID, QUEUE_ID, null);

        verify(queueMapper).associateJob(USER_ID, QUEUE_ID, 21L);
        verifyNoInteractions(collector);
    }

    private static JobDetailDTO job(String url) {
        JobDetailDTO job = new JobDetailDTO();
        job.setId(21L);
        job.setTitle("Java 开发");
        job.setCompanyName("远山科技");
        job.setSourceUrl(url);
        return job;
    }

    @Test
    void listUsesDatabasePaginationAndKeepsRankAndUserFilters() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), ApplyQueue.class);
        when(queueMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<ApplyQueue> page = invocation.getArgument(0);
            LambdaQueryWrapper<ApplyQueue> query = invocation.getArgument(1);
            assertThat(page.getCurrent()).isEqualTo(2);
            assertThat(page.getSize()).isEqualTo(3);
            assertThat(query.getSqlSegment()).containsPattern("user_id = .* AND status = .* AND batch_id = .*")
                    // T230：已评分在前、未评分沉底，其后才按 score / created_at / id
                    .endsWith("ORDER BY (reason LIKE '技能=%' AND (REPLACE(COALESCE(hit_skills,''), ',', '') <> '' "
                            + "OR REPLACE(COALESCE(miss_skills,''), ',', '') <> '')) DESC,score DESC,created_at DESC,id DESC");
            assertThat(query.getParamNameValuePairs()).containsValues(USER_ID, "APPROVED", "batch-1");
            page.setTotal(9);
            page.setRecords(List.of(approvedRow()));
            return page;
        });

        ApplyQueuePage result = service.list(USER_ID, " APPROVED ", " batch-1 ", null, 2, 3);

        assertThat(result.getTotal()).isEqualTo(9);
        assertThat(result.getRecords()).extracting(ApplyQueueView::getId).containsExactly(QUEUE_ID);
    }

    @Test
    void listKeepsTotalWhenPageOffsetExceedsIntegerRange() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), ApplyQueue.class);
        when(queueMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<ApplyQueue> page = invocation.getArgument(0);
            LambdaQueryWrapper<ApplyQueue> query = invocation.getArgument(1);
            assertThat(page.offset()).isEqualTo(214748364600L);
            assertThat(query.getSqlSegment()).doesNotContain("status =", "batch_id =", "source =");
            page.setTotal(1);
            return page;
        });

        ApplyQueuePage result = service.list(USER_ID, " ", "\0", null, Integer.MAX_VALUE, 100);

        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getRecords()).isEmpty();
    }

    // ==================== 发送闸门 ====================

    @Test
    @DisplayName("confirm 不是 true → 直接拒绝，绝不调采集端")
    void sendRequiresExplicitConfirm() {
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(false);
        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("confirm=true");
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("confirm 字段缺失 → 同样拒绝")
    void sendRejectsMissingConfirm() {
        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, new ApplyQueueSendRequest()))
                .isInstanceOf(IllegalArgumentException.class);
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    /**
     * 构造一份"用户在弹窗里确认过"的请求：confirm + 文案快照 + 指纹（T222 ②）。
     *
     * <p>三个字段缺一不可 —— 老测试只塞 confirm 就走得通，恰恰是被修掉的那个洞。
     */
    private ApplyQueueSendRequest confirmed(ApplyQueue row) {
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);
        req.setGreeting(row.getGreeting());
        req.setGreetingHash(GreetingFingerprint.sha256Hex(row.getGreeting()));
        return req;
    }

    @Test
    @DisplayName("T222 ②：没带文案快照/指纹 → 拒绝，绝不调采集端")
    void sendRequiresGreetingSnapshot() {
        ApplyQueueSendRequest onlyConfirm = new ApplyQueueSendRequest();
        onlyConfirm.setConfirm(true);

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, onlyConfirm))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greetingHash");
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("T222 ②：指纹与文案对不上 → 拒绝（请求体自洽校验）")
    void sendRejectsTamperedHash() {
        ApplyQueue row = approvedRow();
        ApplyQueueSendRequest req = confirmed(row);
        req.setGreetingHash(GreetingFingerprint.sha256Hex("另一段完全不同的文案"));

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("指纹");
        // T229 起指纹自洽校验前移到读库之前：请求本身不成立时，连队列行都不该去查。
        verifyNoInteractions(queueMapper);
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("T222 ②：库内文案在确认后被改 → 409「文案已更新」，且一条都不发")
    void sendRejectsStaleSnapshot() {
        ApplyQueue row = approvedRow();
        // 用户看到的是这一份（快照）
        String snapshot = row.getGreeting();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);

        // 期间"重新生成草稿"把库里的文案换掉了
        row.setGreeting("你好，我是刚重新生成的另一段招呼语。");

        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);
        req.setGreeting(snapshot);
        req.setGreetingHash(GreetingFingerprint.sha256Hex(snapshot));

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, req))
                .isInstanceOf(BusinessException.class)
                .hasMessage("文案已更新，请重新确认")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(902);
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("PENDING 未通过就发 → 拒绝")
    void sendRequiresApproved() {
        ApplyQueue row = approvedRow();
        row.setStatus(ApplyQueueServiceImpl.PENDING);
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, confirmed(row)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已通过");
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("别人的队列项 → 拒绝，且不看一眼采集端")
    void sendRejectsOtherUsersRow() {
        ApplyQueue row = approvedRow();
        row.setUserId(999L);
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, confirmed(row)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无权");
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("24 小时内同链接已成功发过 → 拒绝重复投递")
    void sendRejectsDuplicateWithin24Hours() {
        ApplyQueue row = approvedRow();
        ApplyQueue sent = new ApplyQueue();
        sent.setId(99L);
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(queueMapper.findRecentSent(USER_ID, row.getJobUrl())).thenReturn(sent);

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, confirmed(row)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("24 小时");
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    // ==================== 成功 / 失败 ====================

    @Test
    @DisplayName("确认发送成功 → SENT + sent_at；token 用后作废")
    void sendSuccessWritesSentAndConsumesToken() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.ok("沟通已发送", "2026-11-24 16:00:00"));
        ApplyQueue row = approvedRow();

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, confirmed(row));

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.SENT);
        assertThat(view.getSentAt()).isNotNull();
        assertThat(view.getFailReason()).isNull();

        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(collector).send(anyLong(), anyString(), anyString(), token.capture());
        // token 必须是契约格式 exp.sig（十进制秒 + 小写 hex），无状态、不落库；
        // T222 之后 sig 里还串了 userId，固定向量由 ConfirmTokenServiceTest 钉死。
        String[] parts = token.getValue().split("\\.");
        assertThat(parts).hasSize(2);
        assertThat(parts[0]).matches("\\d+");
        assertThat(parts[1]).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("T222 ⑤：发送请求体里的 userId 必须是登录用户，不是请求体自报的值")
    void sendPassesLoginUserIdToCollector() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.ok("沟通已发送", "2026-11-24 16:00:00"));
        ApplyQueue row = approvedRow();

        service.send(USER_ID, QUEUE_ID, confirmed(row));

        ArgumentCaptor<Long> sentUserId = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<String> sentText = ArgumentCaptor.forClass(String.class);
        verify(collector).send(sentUserId.capture(), anyString(), sentText.capture(), anyString());
        assertThat(sentUserId.getValue()).isEqualTo(USER_ID);
        // 发出去的文本必须是用户确认过的那一份，逐字一致
        assertThat(sentText.getValue()).isEqualTo(row.getGreeting());
    }

    @Test
    @DisplayName("T222 ②：发送成功后 apply_action_log.detail 里留下实际发送的文本")
    void sendWritesActualGreetingIntoActionLog() {
        ApplyQueue row = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.ok("沟通已发送", "2026-11-24 16:00:00"));

        service.send(USER_ID, QUEUE_ID, confirmed(row));

        ArgumentCaptor<ApplyActionLog> logs = ArgumentCaptor.forClass(ApplyActionLog.class);
        verify(actionLogMapper, org.mockito.Mockito.atLeastOnce()).insert(logs.capture());
        ApplyActionLog ok = logs.getAllValues().stream()
                .filter(l -> "APPLY_SEND_OK".equals(l.getAction()))
                .findFirst().orElseThrow();
        assertThat(ok.getDetail()).contains("SUCCESS").contains("greeting=" + row.getGreeting());
    }

    @Test
    void previousReceiptKeepsItsTimestampAndDoesNotClaimNewGreetingWasSent() {
        ApplyQueue row = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.alreadySent("已发送", "2026-11-24T16:00:00"));

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, confirmed(row));

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.SENT);
        assertThat(view.getSentAt()).isEqualTo(java.time.LocalDateTime.of(2026, 11, 24, 16, 0));
        ArgumentCaptor<ApplyActionLog> logs = ArgumentCaptor.forClass(ApplyActionLog.class);
        verify(actionLogMapper, org.mockito.Mockito.atLeastOnce()).insert(logs.capture());
        ApplyActionLog previous = logs.getAllValues().stream()
                .filter(log -> "APPLY_SEND_OK".equals(log.getAction()))
                .findFirst().orElseThrow();
        assertThat(previous.getDetail()).contains("2026-11-24T16:00:00").doesNotContain(row.getGreeting());
    }

    @Test
    @DisplayName("采集端失败 → FAILED + failReason，不自动重试")
    void sendFailureWritesFailedWithoutRetry() {
        ApplyQueue row = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.failed("采集端未启动，连接失败"));

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, confirmed(row));

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.FAILED);
        assertThat(view.getFailReason()).contains("采集端未启动");
        assertThat(view.getSentAt()).isNull();
        verify(collector).send(anyLong(), anyString(), anyString(), anyString()); // 恰好一次
    }

    @Test
    @DisplayName("平台回 24h 去重拒绝 → 原样落 failReason，不当成功")
    void sendFailureFromCollectorDedup() {
        ApplyQueue row = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.failed("该岗位 24 小时内已联系过"));

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, confirmed(row));
        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.FAILED);
        assertThat(view.getFailReason()).contains("24 小时");
    }

    // ==================== 通过 / 跳过 ====================

    @Test
    @DisplayName("通过 → APPROVED；跳过 → REJECTED；两者都不碰采集端")
    void approveAndRejectNeverSend() {
        ApplyQueue row = approvedRow();
        row.setStatus(ApplyQueueServiceImpl.PENDING);
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        ApplyQueueStatusRequest approve = new ApplyQueueStatusRequest();
        approve.setStatus(ApplyQueueServiceImpl.APPROVED);

        assertThat(service.changeStatus(USER_ID, QUEUE_ID, approve).getStatus())
                .isEqualTo(ApplyQueueServiceImpl.APPROVED);

        ApplyQueueStatusRequest reject = new ApplyQueueStatusRequest();
        reject.setStatus(ApplyQueueServiceImpl.REJECTED);
        assertThat(service.changeStatus(USER_ID, QUEUE_ID, reject).getStatus())
                .isEqualTo(ApplyQueueServiceImpl.REJECTED);
        verify(collector, never()).send(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("SENT 是终态，不能再跳过")
    void sentIsTerminal() {
        ApplyQueue row = approvedRow();
        row.setStatus(ApplyQueueServiceImpl.SENT);
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        ApplyQueueStatusRequest reject = new ApplyQueueStatusRequest();
        reject.setStatus(ApplyQueueServiceImpl.REJECTED);

        assertThatThrownBy(() -> service.changeStatus(USER_ID, QUEUE_ID, reject))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能再改");
    }

    // ==================== 检索入库 ====================

    @Test
    @DisplayName("检索：batchId 非空、打分入库、每条记 SEARCH 留痕")
    void searchPersistsScoredRows() {
        CollectorJobItem item = new CollectorJobItem();
        item.setTitle("Java 开发工程师");
        item.setCompany("某科技");
        item.setCity("长沙");
        item.setSalary("15-25K");
        item.setSkills(List.of("Java", "MySQL"));
        item.setSourceUrl("https://www.zhipin.com/job_detail/x1.html");
        com.smartrecruit.match.feign.dto.ResumeDTO resume =
                new com.smartrecruit.match.feign.dto.ResumeDTO();
        resume.setId(20L);
        when(queueMapper.selectLatestResumeByUserId(USER_ID)).thenReturn(resume);
        com.smartrecruit.match.scoring.model.ResumeSkillRow javaSkill =
                new com.smartrecruit.match.scoring.model.ResumeSkillRow();
        javaSkill.setSkillName("Java");
        com.smartrecruit.match.scoring.model.ResumeSkillRow mysqlSkill =
                new com.smartrecruit.match.scoring.model.ResumeSkillRow();
        mysqlSkill.setSkillName("MySQL");
        when(scoringDataMapper.selectResumeSkills(20L)).thenReturn(List.of(javaSkill, mysqlSkill));
        when(collector.search("Java", "长沙", 10)).thenReturn(List.of(item));

        ApplyQueueSearchRequest req = new ApplyQueueSearchRequest();
        req.setKeyword("Java");
        req.setCity("长沙");

        var result = service.search(USER_ID, "Bearer fake", req);

        assertThat(result.getBatchId()).isNotBlank();
        assertThat(result.getFound()).isEqualTo(1);
        assertThat(result.getNewCount()).isEqualTo(1);
        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getHitSkills()).contains("Java");
        assertThat(result.getItems().get(0).getScore()).isGreaterThan(0);
        verify(actionLogMapper).insert(any(ApplyActionLog.class));
    }

    @Test
    @DisplayName("检索：没简历也能打分（中性分），不抛异常")
    void searchWithoutResume() {
        CollectorJobItem item = new CollectorJobItem();
        item.setTitle("Java 开发");
        when(collector.search("Java", null, 5)).thenReturn(Collections.singletonList(item));
        ApplyQueueSearchRequest req = new ApplyQueueSearchRequest();
        req.setKeyword("Java");
        req.setLimit(5);

        var result = service.search(USER_ID, "Bearer fake", req);
        assertThat(result.getNewCount()).isEqualTo(1);
        assertThat(result.getItems().get(0).getScoreDetail()).isNotNull();
    }

    @Test
    @DisplayName("检索数量越界 → 拒绝，不打采集端")
    void searchRejectsBadLimit() {
        ApplyQueueSearchRequest req = new ApplyQueueSearchRequest();
        req.setKeyword("Java");
        req.setLimit(999);
        assertThatThrownBy(() -> service.search(USER_ID, "Bearer fake", req))
                .isInstanceOf(IllegalArgumentException.class);
        verify(collector, never()).search(anyString(), any(), anyInt());
    }
}

package com.smartrecruit.match.service.impl;

import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.client.CollectorJobItem;
import com.smartrecruit.match.dto.ApplyQueueSearchRequest;
import com.smartrecruit.match.dto.ApplyQueueSendRequest;
import com.smartrecruit.match.dto.ApplyQueueStatusRequest;
import com.smartrecruit.match.dto.ApplyQueueView;
import com.smartrecruit.match.entity.ApplyActionLog;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.idempotency.ConfirmTokenService;
import com.smartrecruit.match.mapper.ApplyActionLogMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.service.GreetingDraftService;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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

    private ConfirmTokenService tokens;
    private ApplyQueueServiceImpl service;

    @BeforeEach
    void setUp() {
        tokens = new ConfirmTokenService(TEST_SECRET);
        service = new ApplyQueueServiceImpl(queueMapper, actionLogMapper, scoringDataMapper,
                greetingDraftService, collector, tokens);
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

    // ==================== 发送闸门 ====================

    @Test
    @DisplayName("confirm 不是 true → 直接拒绝，绝不调采集端")
    void sendRequiresExplicitConfirm() {
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(false);
        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("confirm=true");
        verify(collector, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("confirm 字段缺失 → 同样拒绝")
    void sendRejectsMissingConfirm() {
        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, new ApplyQueueSendRequest()))
                .isInstanceOf(IllegalArgumentException.class);
        verify(collector, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("PENDING 未通过就发 → 拒绝")
    void sendRequiresApproved() {
        ApplyQueue row = approvedRow();
        row.setStatus(ApplyQueueServiceImpl.PENDING);
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已通过");
        verify(collector, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("别人的队列项 → 拒绝，且不看一眼采集端")
    void sendRejectsOtherUsersRow() {
        ApplyQueue row = approvedRow();
        row.setUserId(999L);
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无权");
        verify(collector, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("24 小时内同链接已成功发过 → 拒绝重复投递")
    void sendRejectsDuplicateWithin24Hours() {
        ApplyQueue row = approvedRow();
        ApplyQueue sent = new ApplyQueue();
        sent.setId(99L);
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(queueMapper.findRecentSent(USER_ID, row.getJobUrl())).thenReturn(sent);
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("24 小时");
        verify(collector, never()).send(anyString(), anyString(), anyString());
    }

    // ==================== 成功 / 失败 ====================

    @Test
    @DisplayName("确认发送成功 → SENT + sent_at；token 用后作废")
    void sendSuccessWritesSentAndConsumesToken() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());
        when(collector.send(anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.ok("沟通已发送", "2026-11-24 16:00:00"));
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, req);

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.SENT);
        assertThat(view.getSentAt()).isNotNull();
        assertThat(view.getFailReason()).isNull();

        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(collector).send(anyString(), anyString(), token.capture());
        // token 必须是契约格式 exp.sig（十进制秒 + 小写 hex），无状态、不落库
        String[] parts = token.getValue().split("\\.");
        assertThat(parts).hasSize(2);
        assertThat(parts[0]).matches("\\d+");
        assertThat(parts[1]).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("采集端失败 → FAILED + failReason，不自动重试")
    void sendFailureWritesFailedWithoutRetry() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());
        when(collector.send(anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.failed("采集端未启动，连接失败"));
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, req);

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.FAILED);
        assertThat(view.getFailReason()).contains("采集端未启动");
        assertThat(view.getSentAt()).isNull();
        verify(collector).send(anyString(), anyString(), anyString()); // 恰好一次
    }

    @Test
    @DisplayName("平台回 24h 去重拒绝 → 原样落 failReason，不当成功")
    void sendFailureFromCollectorDedup() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());
        when(collector.send(anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.failed("该岗位 24 小时内已联系过"));
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, req);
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
        verify(collector, never()).send(anyString(), anyString(), anyString());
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

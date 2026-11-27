package com.smartrecruit.match.service.impl;

import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.dto.AiApplicationResult;
import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.dto.ApplyQueueSendRequest;
import com.smartrecruit.match.dto.ApplyQueueView;
import com.smartrecruit.match.entity.ApplyActionLog;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.idempotency.ConfirmTokenService;
import com.smartrecruit.match.mapper.ApplyActionLogMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.service.ApplicationService;
import com.smartrecruit.match.service.GreetingDraftService;
import com.smartrecruit.match.support.GreetingFingerprint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T229：{@code send()} 与对账补记怎么接到"落投递记录"上。
 *
 * <p>落库本身（岗位落库 / 幂等 / 只前进不回退）在 {@code AiApplicationLandingServiceT229Test}
 * 里钉；这里只钉<b>接线</b>：什么结局该调、什么结局不许调、调失败了发送结果还在不在。
 * 构造器与 T221 起的签名一致（本单没有给 {@code ApplyQueueServiceImpl} 加依赖）。
 */
@ExtendWith(MockitoExtension.class)
class ApplyQueueSendLandingT229Test {

    private static final long USER_ID = 5L;
    private static final long QUEUE_ID = 21L;
    /** 48 位 hex，仅测试用；生产读环境变量 TSG_APPLY_TOKEN_SECRET。 */
    private static final String TEST_SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef";

    @Mock private ApplyQueueMapper queueMapper;
    @Mock private ApplyActionLogMapper actionLogMapper;
    @Mock private ScoringDataMapper scoringDataMapper;
    @Mock private GreetingDraftService greetingDraftService;
    @Mock private CollectorApplyClient collector;
    @Mock private ApplicationService applicationService;

    private ApplyQueueServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ApplyQueueServiceImpl(queueMapper, actionLogMapper, scoringDataMapper,
                greetingDraftService, collector, new ConfirmTokenService(TEST_SECRET), applicationService);
    }

    /** 外部岗位（job_id 为空）、已通过、带文案 —— 可以发送的那一行。 */
    private static ApplyQueue approvedRow() {
        ApplyQueue row = new ApplyQueue();
        row.setId(QUEUE_ID);
        row.setUserId(USER_ID);
        row.setStatus(ApplyQueueServiceImpl.APPROVED);
        row.setGreeting("您好，我对这个岗位很感兴趣。");
        row.setJobUrl("https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html");
        row.setTitle("湖南方言AI标注-实习");
        row.setCompany("甲骨易");
        return row;
    }

    private static ApplyQueueSendRequest confirmed(ApplyQueue row) {
        ApplyQueueSendRequest req = new ApplyQueueSendRequest();
        req.setConfirm(true);
        req.setGreeting(row.getGreeting());
        req.setGreetingHash(GreetingFingerprint.sha256Hex(row.getGreeting()));
        return req;
    }

    private static AiLandingResult landed(long jobId) {
        AiApplicationResult app = new AiApplicationResult();
        app.setApplicationId(25L);
        app.setJobId(jobId);
        app.setCreated(true);
        app.setStatus("APPLIED");
        AiLandingResult result = new AiLandingResult();
        result.setJobId(jobId);
        result.setJobCreated(true);
        result.setApplication(app);
        return result;
    }

    /**
     * send() 最后会用 verifiedJobId() 回库核验"队列行挂的岗位真的存在"才把 jobId 放进返回值。
     * 真库上刚落的岗位就在那里；这里把它模拟出来。
     */
    private void givenLandedJobExists() {
        JobDetailDTO landed = new JobDetailDTO();
        landed.setId(2275L);
        landed.setSourceUrl("https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html");
        when(queueMapper.selectLocalJob(2275L)).thenReturn(landed);
    }

    /** 收集某个 action 的留痕；一条都没有时返回空列表（不要求至少一次）。 */
    private List<ApplyActionLog> logsOf(String action) {
        ArgumentCaptor<ApplyActionLog> logs = ArgumentCaptor.forClass(ApplyActionLog.class);
        verify(actionLogMapper, atLeast(0)).insert(logs.capture());
        return logs.getAllValues().stream().filter(l -> action.equals(l.getAction())).toList();
    }

    // ==================== send()：什么结局该落库 ====================

    @Test
    @DisplayName("发送成功 → 恰好落一次库（alreadySent=false），返回的 jobId 就是落库后的岗位")
    void sendSuccessLandsOnce() {
        ApplyQueue row = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.ok("沟通已发送", "2026-11-27 08:50:25"));
        when(applicationService.landSentApplication(USER_ID, QUEUE_ID, false)).thenReturn(landed(2275L));
        givenLandedJobExists();

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, confirmed(row));

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.SENT);
        assertThat(view.getJobId()).isEqualTo(2275L);
        assertThat(view.getSendNote()).isNull();
        List<ApplyActionLog> ok = logsOf("APPLY_LAND_OK");
        assertThat(ok).hasSize(1);
        assertThat(ok.get(0).getDetail()).contains("jobId=2275").contains("applicationId=25").contains("via=send");
        assertThat(logsOf("APPLY_LAND_FAIL")).isEmpty();
    }

    @Test
    @DisplayName("409「24 小时内已发过」对账 → 同样落库，且带 alreadySent=true")
    void alreadySentReconcileAlsoLands() {
        ApplyQueue row = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.alreadySent("已发送", "2026-11-27T08:50:25"));
        when(applicationService.landSentApplication(USER_ID, QUEUE_ID, true)).thenReturn(landed(2275L));
        givenLandedJobExists();

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, confirmed(row));

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.SENT);
        // 原有的"24 小时内已发过"提示原样保留，不被落库结果顶掉
        assertThat(view.getSendNote()).startsWith("24 小时内已发过");
        assertThat(logsOf("APPLY_LAND_OK")).hasSize(1);
    }

    @Test
    @DisplayName("发送失败 → 一次都不许落库（失败的行不产生投递记录）")
    void sendFailureNeverLands() {
        ApplyQueue row = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.failed("发送结果待核实"));

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, confirmed(row));

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.FAILED);
        verify(applicationService, never()).landSentApplication(anyLong(), anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("落库失败 → 发送结果仍是 SENT、不向上抛；提示里写明投递记录没进去")
    void landingFailureDoesNotTurnASentIntoAnError() {
        ApplyQueue row = approvedRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(collector.send(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(CollectorApplyClient.SendResult.ok("沟通已发送", "2026-11-27 08:50:25"));
        doThrow(new IllegalStateException("Unknown column 'x'"))
                .when(applicationService).landSentApplication(anyLong(), anyLong(), anyBoolean());

        ApplyQueueView view = service.send(USER_ID, QUEUE_ID, confirmed(row));

        assertThat(view.getStatus()).isEqualTo(ApplyQueueServiceImpl.SENT);
        assertThat(view.getSentAt()).isNotNull();
        assertThat(view.getSendNote()).contains("招呼语已发送").contains("Unknown column");
        List<ApplyActionLog> fail = logsOf("APPLY_LAND_FAIL");
        assertThat(fail).hasSize(1);
        assertThat(fail.get(0).getDetail()).contains("Unknown column");
        assertThat(logsOf("APPLY_LAND_OK")).isEmpty();
    }

    @Test
    @DisplayName("闸门没过（没点确认）→ 既不发也不落库；第一道闸在读库之前，队列行都不该被读")
    void rejectedSendNeverLands() {
        ApplyQueueSendRequest unconfirmed = new ApplyQueueSendRequest();
        unconfirmed.setConfirm(true);
        unconfirmed.setGreeting("x");
        unconfirmed.setGreetingHash("bad-hash");   // 自洽校验也过不了

        assertThatThrownBy(() -> service.send(USER_ID, QUEUE_ID, unconfirmed))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(collector, applicationService, queueMapper);
    }

    // ==================== 对账补记 ====================

    @Test
    @DisplayName("对账补记：落一次库并留痕，全程不碰采集端")
    void syncLandsOnceWithoutTouchingCollector() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());
        when(applicationService.landSentApplication(USER_ID, QUEUE_ID, false)).thenReturn(landed(2275L));

        AiLandingResult result = service.syncApplication(USER_ID, QUEUE_ID);

        assertThat(result.getJobId()).isEqualTo(2275L);
        assertThat(result.getApplication().getApplicationId()).isEqualTo(25L);
        List<ApplyActionLog> ok = logsOf("APPLY_LAND_OK");
        assertThat(ok).hasSize(1);
        assertThat(ok.get(0).getDetail()).contains("via=sync-application");
        verifyNoInteractions(collector);
    }

    @Test
    @DisplayName("对账补记：不是 SENT 的行由落库服务拒绝，异常原样返回给调用方（不吞）")
    void syncDoesNotSwallowRejections() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());
        doThrow(new IllegalArgumentException("只有已发送的队列记录才能落投递记录（当前状态=FAILED）"))
                .when(applicationService).landSentApplication(anyLong(), anyLong(), anyBoolean());

        assertThatThrownBy(() -> service.syncApplication(USER_ID, QUEUE_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("只有已发送");

        assertThat(logsOf("APPLY_LAND_OK")).isEmpty();
        verifyNoInteractions(collector);
    }

    @Test
    @DisplayName("对账补记：别人的队列行 → 拒绝，不落库")
    void syncRejectsAnotherUsersRow() {
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(approvedRow());

        assertThatThrownBy(() -> service.syncApplication(999L, QUEUE_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无权操作");

        verify(applicationService, never()).landSentApplication(anyLong(), anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("对账补记：队列行不存在 → 拒绝，不落库")
    void syncRejectsMissingRow() {
        when(queueMapper.selectById(999999L)).thenReturn(null);

        assertThatThrownBy(() -> service.syncApplication(USER_ID, 999999L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不存在");

        verify(applicationService, never()).landSentApplication(anyLong(), anyLong(), anyBoolean());
    }
}

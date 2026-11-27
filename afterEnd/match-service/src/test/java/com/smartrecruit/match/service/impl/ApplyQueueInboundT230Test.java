package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.client.CollectorInboundItem;
import com.smartrecruit.match.dto.ApplyInboundSyncResult;
import com.smartrecruit.match.dto.ApplyQueueView;
import com.smartrecruit.match.entity.ApplyActionLog;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.idempotency.ConfirmTokenService;
import com.smartrecruit.match.mapper.ApplyActionLogMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.ApplyQueueScorer;
import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import com.smartrecruit.match.service.ApplicationService;
import com.smartrecruit.match.service.GreetingDraftService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T230：主动找上门的会话进队列（INBOUND）。
 *
 * <p>钉的是四条行为契约，每条都对应验收里的一个数字：
 * <ol>
 *   <li>没技能就不评分（score=0 + 未评分 reason），且不去读简历；</li>
 *   <li>同一会话再同步一次不新建行（幂等 = 验收③ 的"重复 sync 不重复"）；</li>
 *   <li>撞上已有行只刷最后一句 / 来源 / 时间，<b>status 一个字不动</b>；</li>
 *   <li>采集端失败时一行都不写，但留下失败留痕。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class ApplyQueueInboundT230Test {

    private static final Long USER_ID = 5L;
    private static final Long QUEUE_ID = 20L;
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

    /** 「滕女士 · 广州浅川科技 · 初级java开发工程师 · 方便发一份你的简历过来吗？」，没抓到岗位链接。 */
    private static CollectorInboundItem tengLady() {
        CollectorInboundItem item = new CollectorInboundItem();
        item.setPeerName("滕女士");
        item.setCompany("广州浅川科技有限公司");
        item.setRole("人事主管");
        item.setLastMessage("方便发一份你的简历过来吗？");
        item.setAt("昨天");
        item.setJobTitle("初级java开发工程师");
        item.setSalary("11-16K");
        item.setCity("广州");
        item.setJobUrl("");
        return item;
    }

    private static ApplyQueue existingRow(String source, String status) {
        ApplyQueue row = new ApplyQueue();
        row.setId(QUEUE_ID);
        row.setUserId(USER_ID);
        row.setSource(source);
        row.setStatus(status);
        row.setScore(0);
        row.setReason("手工登记（T227 真实发送验收）：该岗位无技能数据，未参与评分");
        row.setJobUrl("https://www.zhipin.com/job_detail/0fb5598dee13edfd0nx60t-8ElZU.html");
        return row;
    }

    /** 模拟数据库给新行派自增 id（insert 是 void，所以 Answer 必须用块体显式 return）。 */
    private void assignIdOnInsert() {
        doAnswer(call -> {
            ((ApplyQueue) call.getArgument(0)).setId(QUEUE_ID);
            return 1;
        }).when(queueMapper).insert(any(ApplyQueue.class));
    }

    private ApplyQueue captureInsert() {
        ArgumentCaptor<ApplyQueue> captor = ArgumentCaptor.forClass(ApplyQueue.class);
        verify(queueMapper).insert(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("没抓到岗位链接 + 没技能 → 新建未评分的 INBOUND 行，不去读简历")
    void createsUnscoredInboundRowWithoutTouchingResume() {
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(tengLady()));
        assignIdOnInsert();

        ApplyInboundSyncResult result = service.syncInbound(USER_ID, null);

        assertThat(result.getFound()).isEqualTo(1);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getUpdated()).isZero();
        ApplyQueue row = captureInsert();
        assertThat(row.getSource()).isEqualTo(ApplyQueueServiceImpl.INBOUND);
        assertThat(row.getStatus()).isEqualTo("PENDING");
        assertThat(row.getScore()).isZero();
        assertThat(row.getReason()).isEqualTo(ApplyQueueScorer.UNSCORED_REASON);
        assertThat(row.getHitSkills()).isNull();
        assertThat(row.getMissSkills()).isNull();
        // 没有岗位链接 → 合成键，绝不能留 NULL（uk_user_url 对 NULL 不去重）
        assertThat(row.getJobUrl()).startsWith("inbound:");
        assertThat(row.getTitle()).isEqualTo("初级java开发工程师");
        assertThat(row.getCompany()).isEqualTo("广州浅川科技有限公司");
        assertThat(row.getInboundSummary()).isEqualTo("滕女士：方便发一份你的简历过来吗？");
        assertThat(result.getItems().get(0).isScored()).isFalse();
        assertThat(result.getItems().get(0).getSource()).isEqualTo("INBOUND");
        verify(queueMapper, never()).selectLatestResumeByUserId(anyLong());
        verify(queueMapper, never()).touchInbound(anyLong(), anyLong(), anyString());
    }

    @Test
    @DisplayName("同一个无链接会话，两次同步算出同一个合成键（幂等的前提）")
    void syntheticKeyIsStableAcrossSyncs() {
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(tengLady()));
        assignIdOnInsert();

        service.syncInbound(USER_ID, null);
        service.syncInbound(USER_ID, null);

        ArgumentCaptor<ApplyQueue> captor = ArgumentCaptor.forClass(ApplyQueue.class);
        verify(queueMapper, times(2)).insert(captor.capture());
        assertThat(captor.getAllValues().get(0).getJobUrl())
                .isEqualTo(captor.getAllValues().get(1).getJobUrl());
    }

    @Test
    @DisplayName("验收③：第二次同步撞上已有行 → 不新建、内容没变就一行都不写")
    void secondSyncOfSameConversationCreatesNoSecondRow() {
        ApplyQueue first = existingRow("INBOUND", "PENDING");
        first.setJobUrl("inbound:fixed");
        first.setInboundSummary("滕女士：方便发一份你的简历过来吗？");
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(tengLady()));
        when(queueMapper.findByPosting(eq(USER_ID), anyString())).thenReturn(null, first);

        ApplyInboundSyncResult firstRun = service.syncInbound(USER_ID, null);
        ApplyInboundSyncResult secondRun = service.syncInbound(USER_ID, null);

        assertThat(firstRun.getCreated()).isEqualTo(1);
        assertThat(secondRun.getCreated()).isZero();
        assertThat(secondRun.getUpdated()).isZero();
        assertThat(secondRun.getUnchanged()).isEqualTo(1);
        verify(queueMapper, times(1)).insert(any(ApplyQueue.class));
    }

    @Test
    @DisplayName("撞上 T227 手工登记的 SEARCH 行 → 来源升为 INBOUND、status 不动")
    void legacySearchRowBecomesInboundButKeepsItsStatus() {
        ApplyQueue legacy = existingRow("SEARCH", "FAILED");
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(tengLady()));
        when(queueMapper.findByPosting(eq(USER_ID), anyString())).thenReturn(legacy);
        when(queueMapper.touchInbound(eq(USER_ID), eq(QUEUE_ID), anyString())).thenReturn(1);

        ApplyInboundSyncResult result = service.syncInbound(USER_ID, null);

        assertThat(result.getCreated()).isZero();
        assertThat(result.getUpdated()).isEqualTo(1);
        ApplyQueueView view = result.getItems().get(0);
        assertThat(view.getSource()).isEqualTo("INBOUND");
        assertThat(view.getStatus()).isEqualTo("FAILED"); // 他已经发过/失败的结论不能被同步抹掉
        assertThat(view.getInboundSummary()).isEqualTo("滕女士：方便发一份你的简历过来吗？");
        // 只允许走那一条带条件的 touchInbound；整行 updateById 一律不许（那才会碰到 status）
        verify(queueMapper, never()).updateById(any(ApplyQueue.class));
        verify(queueMapper, never()).insert(any(ApplyQueue.class));
    }

    @Test
    @DisplayName("并发同步撞唯一键 → 按「已存在」处理，不新建第二行")
    void duplicateKeyOnInsertFallsBackToExistingRow() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), ApplyQueue.class);
        ApplyQueue legacy = existingRow("SEARCH", "SENT");
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(tengLady()));
        when(queueMapper.findByPosting(eq(USER_ID), anyString())).thenReturn(null);
        doThrow(new DuplicateKeyException("uk_user_url"))
                .when(queueMapper).insert(any(ApplyQueue.class));
        when(queueMapper.selectOne(any())).thenReturn(legacy);
        when(queueMapper.touchInbound(eq(USER_ID), eq(QUEUE_ID), anyString())).thenReturn(1);

        ApplyInboundSyncResult result = service.syncInbound(USER_ID, null);

        assertThat(result.getCreated()).isZero();
        assertThat(result.getUpdated()).isEqualTo(1);
        assertThat(result.getItems().get(0).getStatus()).isEqualTo("SENT");
    }

    @Test
    @DisplayName("岗位链接命中库内岗位且岗位有技能 → 照常打分（scored=true）")
    void scoresWhenLocalJobHasSkills() {
        String posting = "https://www.zhipin.com/job_detail/0fb5598dee13edfd0nx60t-8ElZU.html";
        CollectorInboundItem item = tengLady();
        item.setJobUrl(posting + "?from=chat");
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(item));
        when(queueMapper.findLocalJobId(posting)).thenReturn(54L);
        JobSkillRow java = new JobSkillRow();
        java.setSkillName("Java");
        when(scoringDataMapper.selectJobSkills(54L)).thenReturn(List.of(java));
        ResumeDTO resume = new ResumeDTO();
        resume.setId(1L);
        resume.setExpectedCity("广州");
        when(queueMapper.selectLatestResumeByUserId(USER_ID)).thenReturn(resume);
        ResumeSkillRow owned = new ResumeSkillRow();
        owned.setSkillName("Java");
        when(scoringDataMapper.selectResumeSkills(1L)).thenReturn(List.of(owned));
        assignIdOnInsert();

        ApplyInboundSyncResult result = service.syncInbound(USER_ID, null);

        ApplyQueue row = captureInsert();
        // 存的是归一化后的链接（去掉 query），和检索入库是同一个键
        assertThat(row.getJobUrl()).isEqualTo(posting);
        assertThat(row.getJobId()).isEqualTo(54L);
        assertThat(row.getScore()).isGreaterThan(0);
        assertThat(row.getReason()).startsWith("技能=");
        assertThat(row.getHitSkills()).isEqualTo("Java"); // 落库是逗号拼接的字符串
        assertThat(result.getItems().get(0).isScored()).isTrue();
    }

    @Test
    @DisplayName("岗位链接命中库内岗位但岗位没技能 → 仍不评分，不读简历")
    void localJobWithoutSkillsStaysUnscored() {
        String posting = "https://www.zhipin.com/job_detail/0fb5598dee13edfd0nx60t-8ElZU.html";
        CollectorInboundItem item = tengLady();
        item.setJobUrl(posting);
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(item));
        when(queueMapper.findLocalJobId(posting)).thenReturn(54L);
        when(scoringDataMapper.selectJobSkills(54L)).thenReturn(List.of());
        assignIdOnInsert();

        service.syncInbound(USER_ID, null);

        ApplyQueue row = captureInsert();
        assertThat(row.getScore()).isZero();
        assertThat(row.getReason()).isEqualTo(ApplyQueueScorer.UNSCORED_REASON);
        verify(queueMapper, never()).selectLatestResumeByUserId(anyLong());
    }

    @Test
    @DisplayName("采集端失败（没开 / 读会话失败）→ 抛出原因、一行都不写、留一条失败痕")
    void collectorFailureWritesNothing() {
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenThrow(new IllegalStateException("采集端未配置已启动浏览器的调试端口"));

        assertThatThrownBy(() -> service.syncInbound(USER_ID, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("调试端口");

        verify(queueMapper, never()).insert(any(ApplyQueue.class));
        verify(queueMapper, never()).touchInbound(anyLong(), anyLong(), anyString());
        ArgumentCaptor<ApplyActionLog> logs = ArgumentCaptor.forClass(ApplyActionLog.class);
        verify(actionLogMapper).insert(logs.capture());
        assertThat(logs.getValue().getAction()).isEqualTo("INBOUND_SYNC_FAIL");
        assertThat(logs.getValue().getDetail()).contains("调试端口");
    }

    @Test
    @DisplayName("采集端单条读取失败的条目 → 计入 skipped，found 照数，一行不写")
    void collectorErrorItemIsCountedAsSkipped() {
        CollectorInboundItem broken = new CollectorInboundItem();
        broken.setError("TimeoutError: Locator.click: Timeout 30000ms exceeded");
        broken.setIndex(3);
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(broken));

        ApplyInboundSyncResult result = service.syncInbound(USER_ID, null);

        assertThat(result.getFound()).isEqualTo(1);   // "拉到几条"要照实数
        assertThat(result.getSkipped()).isEqualTo(1);  // "几条没读到"也要数出来
        assertThat(result.getCreated()).isZero();
        assertThat(result.getItems()).isEmpty();
        verify(queueMapper, never()).insert(any(ApplyQueue.class));
        verify(queueMapper, never()).findByPosting(anyLong(), anyString());
    }

    @Test
    @DisplayName("既没岗位链接、又切不出对方和岗位名 → 没有稳定标识，跳过不收")
    void unidentifiableItemIsSkipped() {
        when(collector.inbound(anyLong(), anyString(), anyInt())).thenReturn(List.of(new CollectorInboundItem()));

        ApplyInboundSyncResult result = service.syncInbound(USER_ID, null);

        assertThat(result.getFound()).isEqualTo(1);
        assertThat(result.getSkipped()).isEqualTo(1);
        assertThat(result.getCreated()).isZero();
        verify(queueMapper, never()).insert(any(ApplyQueue.class));
    }

    @Test
    @DisplayName("limit 越界 → 拒绝，不打采集端")
    void rejectsOutOfRangeLimit() {
        assertThatThrownBy(() -> service.syncInbound(USER_ID, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.syncInbound(USER_ID, 21)).isInstanceOf(IllegalArgumentException.class);
        verify(collector, never()).inbound(anyLong(), anyString(), anyInt());
    }

    @Test
    @DisplayName("回复模板：对方先来找的我，开场是「感谢联系」，且不声称「简历已发」这类系统没做的事")
    void inboundTemplateReadsLikeAReplyNotAColdGreeting() {
        ApplyQueue row = existingRow("INBOUND", "APPROVED");
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);

        String text = service.draft(USER_ID, "fixture", QUEUE_ID, null).getGreeting();

        assertThat(text).startsWith("您好，感谢联系。我对").doesNotContain("简历已发", "简历已发送", "已发送简历");
    }

    @Test
    @DisplayName("SEARCH 行的模板回复不受 T230 影响（开场白原样）")
    void searchTemplateIsUnchanged() {
        ApplyQueue row = existingRow("SEARCH", "APPROVED");
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);

        assertThat(service.draft(USER_ID, "fixture", QUEUE_ID, null).getGreeting()).startsWith("你好，我对");
    }
}

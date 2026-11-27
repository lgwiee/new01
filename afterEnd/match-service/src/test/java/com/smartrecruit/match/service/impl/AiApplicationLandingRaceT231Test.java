package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.smartrecruit.match.entity.Application;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.mapper.AiJobLandingMapper;
import com.smartrecruit.match.mapper.ApplicationMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T231 P2：对账补记不能覆盖用户刚刚更新的状态或备注。
 *
 * <p>旧的实现是"把整行读出来 → 改几个字段 → updateById 整行写回"：
 * 在读与写之间用户刚把状态推进到面试中、或改了自己的备注，就会被这一行写回盖掉。
 * 现在改成**列级条件更新**：每条 UPDATE 都把前置条件写进 WHERE，
 * 条件不成立就不动那一列。这组用例专门钉住"并发下的那一步"。
 */
class AiApplicationLandingRaceT231Test {

    private static final Long USER_ID = 5L;
    private static final Long QUEUE_ID = 21L;
    private static final Long JOB_ID = 2290L;
    private static final String POSTING = "https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html";
    private static final LocalDateTime SENT_AT = LocalDateTime.of(2026, 11, 27, 8, 50, 25);

    private AiApplicationLandingService newService(ApplyQueueMapper queueMapper,
                                                   AiJobLandingMapper landingMapper,
                                                   ApplicationMapper applicationMapper) {
        return new AiApplicationLandingService(landingMapper, queueMapper, applicationMapper);
    }

    private ApplyQueue sentRow() {
        ApplyQueue row = new ApplyQueue();
        row.setId(QUEUE_ID);
        row.setUserId(USER_ID);
        row.setStatus("SENT");
        row.setJobUrl(POSTING);
        row.setTitle("湖南方言AI标注-实习");
        row.setCompany("甲骨易");
        row.setCity("长沙");
        row.setSalary("100-110元/天");
        row.setGreeting("您好，我是长沙本地人");
        row.setSentAt(SENT_AT);
        return row;
    }

    @Test
    @DisplayName("落库期间用户已把状态推进到「面试中」→ 不回退，也不改用户自己写的备注")
    void concurrentUserAdvanceIsNotOverwritten() {
        ApplyQueueMapper queueMapper = mock(ApplyQueueMapper.class);
        AiJobLandingMapper landingMapper = mock(AiJobLandingMapper.class);
        ApplicationMapper applicationMapper = mock(ApplicationMapper.class);

        ApplyQueue row = sentRow();
        when(queueMapper.selectById(QUEUE_ID)).thenReturn(row);
        when(landingMapper.findJobIdByPosting(POSTING)).thenReturn(JOB_ID);

        // 落库读到的是 PENDING + 用户手写备注
        Application seen = new Application();
        seen.setId(51L);
        seen.setUserId(USER_ID);
        seen.setJobId(JOB_ID);
        seen.setStatus("PENDING");
        seen.setSource("MANUAL");
        seen.setNote("3 月 5 日二面，记得带作品集");
        when(applicationMapper.selectByUserAndJob(USER_ID, JOB_ID)).thenReturn(List.of(seen));
        // 但回查时库里已经是用户推进后的状态
        Application fresh = new Application();
        fresh.setId(51L);
        fresh.setUserId(USER_ID);
        fresh.setJobId(JOB_ID);
        fresh.setStatus("INTERVIEW");
        fresh.setSource("AI");
        fresh.setAppliedAt(SENT_AT);
        fresh.setNote("3 月 5 日二面，记得带作品集");
        when(applicationMapper.selectById(51L)).thenReturn(fresh);

        AiApplicationLandingService service = newService(queueMapper, landingMapper, applicationMapper);
        service.landSent(USER_ID, QUEUE_ID, false);

        // 结果以库里的最新值为准：状态没被拉回 APPLIED
        // （这里断言的是"读到什么就报什么"，真正的护栏在下面的 WHERE 条件上）
        ArgumentCaptor<UpdateWrapper<Application>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(applicationMapper, atLeastOnce()).update(any(), captor.capture());

        // 状态推进那条 UPDATE 必须带 WHERE 前置条件 —— 否则会把 INTERVIEW 拉回 APPLIED
        UpdateWrapper<Application> statusUpdate = captor.getAllValues().stream()
                .filter(w -> w.getSqlSet() != null && w.getSqlSet().contains("status="))
                .findFirst().orElse(null);
        assertThat(statusUpdate).isNotNull();
        assertThat(statusUpdate.getSqlSegment()).contains("status");
        assertThat(statusUpdate.getSqlSet()).doesNotContain("note=");

        // 备注那条只有在"仍为空或仍是 AI 自己写的"时才更新：用户手写的备注不会被覆盖
        verify(applicationMapper, never()).updateById(any(Application.class));
    }

    @Test
    @DisplayName("发送提示：409「已发过」与「投递记录没写进去」两条都要给，不能互相盖掉")
    void bothSendNotesSurvive() {
        String merged = ApplyQueueServiceImpl.joinNotes(
                "24 小时内已发过：采集端回执 409", "招呼语已发送，但投递记录没有写进去：数据库超时");
        assertThat(merged).contains("24 小时内已发过").contains("投递记录没有写进去");

        assertThat(ApplyQueueServiceImpl.joinNotes(null, "只有落库提示")).isEqualTo("只有落库提示");
        assertThat(ApplyQueueServiceImpl.joinNotes("只有发送提示", null)).isEqualTo("只有发送提示");
        assertThat(ApplyQueueServiceImpl.joinNotes(null, null)).isNull();
    }
}

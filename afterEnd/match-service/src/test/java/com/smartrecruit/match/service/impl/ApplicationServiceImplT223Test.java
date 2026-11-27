package com.smartrecruit.match.service.impl;

import com.smartrecruit.match.dto.ApplicationCreateRequest;
import com.smartrecruit.match.dto.ApplicationView;
import com.smartrecruit.match.entity.Application;
import com.smartrecruit.match.mapper.ApplicationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * T223 ①：并发去重的两条路径必须给出**逐字相同**的拒绝。
 *
 * <p>只 mock mapper，不连库、不连 Redis —— 断言的是 service 的语义，
 * 真正的并发（两个 HTTP 请求同时打）在交付报告里给了 SQL + 两个 body 的实测。
 */
class ApplicationServiceImplT223Test {

    private static final long USER_ID = 42L;
    private static final long JOB_ID = 777L;

    private ApplicationMapper mapper;
    private ApplicationServiceImpl service;

    @BeforeEach
    void setUp() {
        mapper = mock(ApplicationMapper.class);
        // T229 起构造器多一个 AI 落库服务；T223 这些用例不经过它，传 null 即可（T229 的用例另有测试类）。
        service = new ApplicationServiceImpl(mapper, null);
        given(mapper.countJob(JOB_ID)).willReturn(1);
    }

    private static Application existRow() {
        Application row = new Application();
        row.setId(1001L);
        row.setUserId(USER_ID);
        row.setJobId(JOB_ID);
        row.setStatus("APPLIED");
        return row;
    }

    private static ApplicationCreateRequest request() {
        ApplicationCreateRequest req = new ApplicationCreateRequest();
        req.setJobId(JOB_ID);
        return req;
    }

    @Test
    @DisplayName("串行重复（先查命中）：400 + 带投递ID与中文状态，不插入")
    void serialDuplicateRejectedBeforeInsert() {
        given(mapper.selectByUserAndJob(USER_ID, JOB_ID)).willReturn(java.util.List.of(existRow()));

        assertThatThrownBy(() -> service.create(USER_ID, request()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("该岗位已在投递流水线中（投递ID=1001，当前状态=已投递）。请直接改那条的状态，不要重复添加。");

        verify(mapper, never()).insert(any(Application.class));
    }

    @Test
    @DisplayName("并发重复（唯一键冲突）：抛的是同一句 400，不是 DuplicateKeyException/500")
    void concurrentDuplicateIsTranslatedToSameBusinessMessage() {
        // ① 先查时还没有（并发两个请求都能通过这一步），② 插入时被唯一键拦下，③ 回查到对方那条
        given(mapper.selectByUserAndJob(USER_ID, JOB_ID))
                .willReturn(java.util.List.of())
                .willReturn(java.util.List.of(existRow()));
        given(mapper.insert(any(Application.class)))
                .willThrow(new DuplicateKeyException("Duplicate entry '42-777' for key 'application.uk_user_job'"));

        assertThatThrownBy(() -> service.create(USER_ID, request()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("该岗位已在投递流水线中（投递ID=1001，当前状态=已投递）。请直接改那条的状态，不要重复添加。");
    }

    @Test
    @DisplayName("冲突但不是同岗位（回查为空）：原样抛出，不误报“已在流水线中”")
    void unrelatedIntegrityViolationIsNotMasked() {
        given(mapper.selectByUserAndJob(anyLong(), anyLong())).willReturn(java.util.List.of());
        DuplicateKeyException boom = new DuplicateKeyException("别的约束");
        given(mapper.insert(any(Application.class))).willThrow(boom);

        assertThatThrownBy(() -> service.create(USER_ID, request())).isSameAs(boom);
    }

    @Test
    @DisplayName("首次投递：插入一次、状态待投递、applied_at 为 null（原有行为不变）")
    void firstCreateInsertsOnce() {
        given(mapper.selectByUserAndJob(USER_ID, JOB_ID)).willReturn(java.util.List.of());
        given(mapper.insert(any(Application.class))).willReturn(1);

        service.create(USER_ID, request());

        ArgumentCaptor<Application> captor = ArgumentCaptor.forClass(Application.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("PENDING");
        assertThat(captor.getValue().getAppliedAt()).isNull();
        assertThat(captor.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(captor.getValue().getJobId()).isEqualTo(JOB_ID);
    }

    @Test
    void openingAnExistingPlanKeepsItsStatusAndUsesTheSameRecord() {
        given(mapper.selectByUserAndJob(USER_ID, JOB_ID)).willReturn(java.util.List.of(existRow()));
        ApplicationView view = new ApplicationView();
        view.setId(1001L);
        view.setStatus("APPLIED");
        given(mapper.selectViewById(1001L)).willReturn(view);

        assertThat(service.track(USER_ID, request())).isSameAs(view);
        assertThat(view.getStatus()).isEqualTo("APPLIED");
        verify(mapper, never()).insert(any(Application.class));
    }

    @Test
    void trackingCannotMarkAJobAsAppliedOrLinkAnUnownedMatch() {
        ApplicationCreateRequest req = request();
        req.setStatus("APPLIED");
        req.setMatchId(90L);
        assertThatThrownBy(() -> service.track(USER_ID, req))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("匹配记录");
        verify(mapper, never()).insert(any(Application.class));

        given(mapper.ownsMatch(USER_ID, JOB_ID, 90L)).willReturn(true);
        service.track(USER_ID, req);
        ArgumentCaptor<Application> insert = ArgumentCaptor.forClass(Application.class);
        verify(mapper).insert(insert.capture());
        assertThat(insert.getValue().getStatus()).isEqualTo("PENDING");
        assertThat(insert.getValue().getAppliedAt()).isNull();
        assertThat(insert.getValue().getMatchId()).isEqualTo(90L);
    }

    @Test
    void addsTheFirstMatchLinkToAPreviouslyTrackedJob() {
        Application alreadyTracked = existRow();
        given(mapper.selectByUserAndJob(USER_ID, JOB_ID)).willReturn(java.util.List.of(alreadyTracked));
        given(mapper.ownsMatch(USER_ID, JOB_ID, 90L)).willReturn(true);
        ApplicationCreateRequest req = request();
        req.setMatchId(90L);

        service.track(USER_ID, req);

        verify(mapper).linkMatch(1001L, USER_ID, 90L);
        verify(mapper, never()).insert(any(Application.class));
        assertThat(alreadyTracked.getStatus()).isEqualTo("APPLIED");
    }
}

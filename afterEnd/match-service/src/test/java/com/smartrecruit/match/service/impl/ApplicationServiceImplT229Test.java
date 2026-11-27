package com.smartrecruit.match.service.impl;

import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.dto.ApplicationCreateRequest;
import com.smartrecruit.match.entity.Application;
import com.smartrecruit.match.mapper.ApplicationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T229：{@code ApplicationService} 这一层只负责两件事 ——
 * <ol>
 *   <li>把"发送成功后的落库"转发给 {@code AiApplicationLandingService}（不在这里重做任何判定）；</li>
 *   <li>堵住 {@code source=AI} 的手动入口：这个来源只代表"招呼语真的发出去了"，手动补记不许选。</li>
 * </ol>
 */
class ApplicationServiceImplT229Test {

    private static final long USER_ID = 5L;
    private static final long JOB_ID = 30L;

    private ApplicationMapper mapper;
    private AiApplicationLandingService landing;
    private ApplicationServiceImpl service;

    @BeforeEach
    void setUp() {
        mapper = mock(ApplicationMapper.class);
        landing = mock(AiApplicationLandingService.class);
        service = new ApplicationServiceImpl(mapper, landing);
    }

    private static ApplicationCreateRequest request(String source) {
        ApplicationCreateRequest req = new ApplicationCreateRequest();
        req.setJobId(JOB_ID);
        req.setSource(source);
        return req;
    }

    @Test
    @DisplayName("发送成功后的落库原样转发（userId / queueId / 是否 409 对账），本层不加不减")
    void landingIsDelegatedUnchanged() {
        AiLandingResult expected = new AiLandingResult();
        when(landing.landSent(USER_ID, 21L, true)).thenReturn(expected);

        assertThat(service.landSentApplication(USER_ID, 21L, true)).isSameAs(expected);

        verify(landing).landSent(USER_ID, 21L, true);
    }

    @Test
    @DisplayName("手动补记时 source=AI → 拒绝，不写库")
    void manualCreateRejectsAiSource() {
        given(mapper.countJob(JOB_ID)).willReturn(1);

        assertThatThrownBy(() -> service.create(USER_ID, request("AI")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能手动选择")
                .hasMessageContaining("RECOMMEND, FAVORITE, MANUAL");

        verify(mapper, never()).insert(any(Application.class));
    }

    @Test
    @DisplayName("大小写 / 中文标签绕不过去：ai、Ai、「AI 投递」一律拒绝")
    void manualCreateRejectsAiSourceInAnySpelling() {
        given(mapper.countJob(JOB_ID)).willReturn(1);

        for (String spelling : new String[] {"ai", "Ai", "AI 投递"}) {
            assertThatThrownBy(() -> service.create(USER_ID, request(spelling)))
                    .as("source=%s", spelling)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("不能手动选择");
        }

        verify(mapper, never()).insert(any(Application.class));
    }

    @Test
    @DisplayName("track（加入投递计划）同样不接受 source=AI")
    void trackRejectsAiSource() {
        given(mapper.countJob(JOB_ID)).willReturn(1);
        given(mapper.selectByUserAndJob(USER_ID, JOB_ID)).willReturn(java.util.List.of());

        assertThatThrownBy(() -> service.track(USER_ID, request("AI")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能手动选择");

        verify(mapper, never()).insert(any(Application.class));
    }

    @Test
    @DisplayName("报错里的「合法取值」不再把 AI 列进去 —— 照着报错传又会撞上拒绝")
    void legalValuesInErrorNoLongerMentionAi() {
        given(mapper.countJob(JOB_ID)).willReturn(1);

        assertThatThrownBy(() -> service.create(USER_ID, request("XYZ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("来源渠道不合法：XYZ")
                .hasMessageContaining("RECOMMEND, FAVORITE, MANUAL")
                .message()
                .doesNotContain("AI");
    }

    @Test
    @DisplayName("原有三种来源照常可用（本单没有改变它们的任何行为）")
    void existingSourcesStillWork() {
        given(mapper.countJob(JOB_ID)).willReturn(1);
        given(mapper.selectByUserAndJob(USER_ID, JOB_ID)).willReturn(java.util.List.of());

        service.track(USER_ID, request("RECOMMEND"));

        verify(mapper).insert(any(Application.class));
    }
}

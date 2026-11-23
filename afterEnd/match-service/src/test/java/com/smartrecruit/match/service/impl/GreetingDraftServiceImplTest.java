package com.smartrecruit.match.service.impl;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.dto.GreetingDraftResponse;
import com.smartrecruit.match.feign.JobFeignClient;
import com.smartrecruit.match.feign.UserAiFeignClient;
import com.smartrecruit.match.feign.dto.AiChatResponseDTO;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.ScoringDataLoader;
import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import com.smartrecruit.match.service.ai.GreetingDraftAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T211：招呼语草稿的四条"不许失败"路径。
 *
 * <p>这一单的红线是"模型挂了、输出脏了，用户仍然拿得到一段能复制的文案（HTTP 200）"。
 * 所以这里用的是 Mockito 顶掉 Feign 与 Mapper，直接验证<b>降级行为</b>，
 * 不去验证提示词长什么样（那是 docs/prompts 的事，改成文字评审更有意义）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GreetingDraftServiceImplTest {

    private static final long JOB_ID = 81L;

    @Mock
    private ScoringDataLoader scoringDataLoader;

    @Mock
    private ScoringDataMapper scoringDataMapper;

    @Mock
    private JobFeignClient jobFeignClient;

    @Mock
    private UserAiFeignClient userAiFeignClient;

    private GreetingDraftServiceImpl service;

    private ResumeDTO resume;

    @BeforeEach
    void setUp() {
        service = new GreetingDraftServiceImpl(scoringDataLoader, scoringDataMapper,
                jobFeignClient, userAiFeignClient, new GreetingDraftAssistant());

        resume = new ResumeDTO();
        resume.setId(1L);
        resume.setUserId(5L);
        resume.setFullName("龙威屹");

        JobDetailDTO job = new JobDetailDTO();
        job.setId(JOB_ID);
        job.setTitle("JAVA/Python开发工程师");
        job.setCompanyName("拓维云创");
        job.setCity("长沙岳麓区");
        when(jobFeignClient.getJobDetail(JOB_ID)).thenReturn(Result.success(job));
    }

    @Test
    @DisplayName("技能完全不重合：不调模型，直接中性模板 + 提示")
    void zeroOverlapSkipsModelAndUsesNeutralTemplate() {
        givenResumeProfile(1L, "Java", "MySQL");
        givenJobSkills(skill(99L, "电话销售", 1), skill(98L, "质检", 1));

        GreetingDraftResponse response = service.draft("Bearer token", resume, JOB_ID);

        assertThat(response.isFallback()).isTrue();
        assertThat(response.getText()).isNotBlank();
        assertThat(response.getNote()).contains("没有重合");
        // 零重合时不花用户的模型额度：这一条是"省额度"承诺的可执行断言
        verifyNoInteractions(userAiFeignClient);
    }

    @Test
    @DisplayName("模型输出含手机号：丢弃并重试一次，仍命中则模板兜底")
    void blockedModelOutputFallsBackAfterOneRetry() {
        givenResumeProfile(1L, "Java", "MySQL");
        givenJobSkills(skill(12L, "Java", 3), skill(31L, "Redis", 2));
        when(userAiFeignClient.chat(anyString(), any()))
                .thenReturn(Result.success(aiOk("你好，我做过 Java 开发，电话 13812345678，希望能进一步沟通。")));

        GreetingDraftResponse response = service.draft("Bearer token", resume, JOB_ID);

        assertThat(response.isFallback()).isTrue();
        assertThat(response.getNote()).contains("手机号");
        // 首次 + 重试一次 = 恰好 2 次，不是无限重试
        verify(userAiFeignClient, times(2)).chat(anyString(), any());
    }

    @Test
    @DisplayName("模型抛异常 / 不可用：不抛 500，返回模板兜底")
    void modelFailureFallsBackWithoutThrowing() {
        givenResumeProfile(1L, "Java", "MySQL");
        givenJobSkills(skill(12L, "Java", 3));
        when(userAiFeignClient.chat(anyString(), any())).thenThrow(new RuntimeException("Read timed out"));

        GreetingDraftResponse response = service.draft("Bearer token", resume, JOB_ID);

        assertThat(response.isFallback()).isTrue();
        assertThat(response.getText()).isNotBlank();
        assertThat(response.getNote()).contains("AI 暂时不可用");
    }

    @Test
    @DisplayName("模型输出合规：直接用模型文案，并标注字面命中的简历事实")
    void acceptsCleanModelOutput() {
        givenResumeProfile(1L, "Java", "MySQL");
        givenJobSkills(skill(12L, "Java", 3), skill(31L, "Redis", 2));
        String draft = "你好，我有 Java 和 MySQL 的开发经验，看到岗位要求里有 Java，"
                + "做过接口与数据相关的开发，希望能进一步沟通，了解岗位的具体情况。";
        when(userAiFeignClient.chat(anyString(), any())).thenReturn(Result.success(aiOk(draft)));

        GreetingDraftResponse response = service.draft("Bearer token", resume, JOB_ID);

        assertThat(response.isFallback()).isFalse();
        assertThat(response.getText()).isEqualTo(draft);
        assertThat(response.getUsedFacts()).contains("技能：Java", "技能：MySQL");
        verify(userAiFeignClient, times(1)).chat(anyString(), any());
    }

    @Test
    @DisplayName("模型输出超长（>120 字）：重试一次后走模板，不把 147 字的小作文发给用户")
    void overlongDraftIsRejectedAndFallsBack() {
        givenResumeProfile(1L, "Java", "MySQL");
        givenJobSkills(skill(12L, "Java", 3), skill(31L, "Redis", 2));
        // 实测 deepseek-chat 的第一版就是这种 140+ 字的写法
        String tooLong = "我是Java开发方向的求职者，有约4个月校内实训基地实习经历，主要用Java、Spring和SpringCloud做开发，"
                + "也接触过MySQL和Kafka。看到岗位要求Java、Spring、SpringCloud，这几项我都有对应实践，"
                + "Python方面目前经验有限但愿意补上，平时也自己写过一些接口和简单的页面。希望能进一步沟通。";
        when(userAiFeignClient.chat(anyString(), any())).thenReturn(Result.success(aiOk(tooLong)));

        GreetingDraftResponse response = service.draft("Bearer token", resume, JOB_ID);

        assertThat(response.isFallback()).isTrue();
        assertThat(response.getNote()).contains("长度不合规");
        verify(userAiFeignClient, times(2)).chat(anyString(), any());
    }

    // ============================ helpers ============================

    private void givenResumeProfile(Long resumeId, String... skillNames) {
        ResumeProfile profile = new ResumeProfile();
        profile.setResumeId(resumeId);
        long id = 12L;
        for (String name : skillNames) {
            profile.getSkillIds().add(id);
            profile.getSkillNames().add(name);
            id++;
        }
        profile.setWorkMonths(6);
        when(scoringDataLoader.loadResumeProfile(any(ResumeDTO.class))).thenReturn(profile);
        when(scoringDataMapper.selectLatestWorkFact(anyLong())).thenReturn(Collections.emptyList());
    }

    private void givenJobSkills(JobSkillRow... rows) {
        when(scoringDataMapper.selectJobSkills(eq(JOB_ID))).thenReturn(Arrays.asList(rows));
    }

    private static JobSkillRow skill(Long skillId, String name, Integer weight) {
        JobSkillRow row = new JobSkillRow();
        row.setSkillId(skillId);
        row.setSkillName(name);
        row.setWeight(weight);
        return row;
    }

    private static AiChatResponseDTO aiOk(String content) {
        AiChatResponseDTO dto = new AiChatResponseDTO();
        dto.setOk(true);
        dto.setAiAvailable(true);
        dto.setSource("free_trial");
        dto.setContent(content);
        return dto;
    }
}

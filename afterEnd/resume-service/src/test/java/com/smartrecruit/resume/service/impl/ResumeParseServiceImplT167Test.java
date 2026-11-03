package com.smartrecruit.resume.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.smartrecruit.resume.client.DeepSeekClient;
import com.smartrecruit.resume.config.ResumeParseProperties;
import com.smartrecruit.resume.dto.AiResumeParseResult;
import com.smartrecruit.resume.entity.Resume;
import com.smartrecruit.resume.entity.ResumeEducation;
import com.smartrecruit.resume.entity.ResumeSkill;
import com.smartrecruit.resume.entity.ResumeWorkExperience;
import com.smartrecruit.resume.entity.SkillTag;
import com.smartrecruit.resume.mapper.ResumeEducationMapper;
import com.smartrecruit.resume.mapper.ResumeMapper;
import com.smartrecruit.resume.mapper.ResumeSkillMapper;
import com.smartrecruit.resume.mapper.ResumeWorkExperienceMapper;
import com.smartrecruit.resume.mapper.SkillTagMapper;
import com.smartrecruit.resume.support.T167Fixtures;
import com.smartrecruit.resume.util.ResumeErrorCodes;
import com.smartrecruit.resume.util.ResumeTextExtractor;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T167 服务层验收：拦非简历，且<b>一次 AI 调用都不发生</b>。
 *
 * <p>这组测试的核心断言不是"状态是 2"，而是 <b>{@code deepSeekClient.parse} 的调用次数</b> ——
 * 工单写得很清楚：一次调用 = 一次真实付费。所以"拒了"必须等价于"模型没被叫过"，
 * 仅仅"拒了但先花了一次钱"不算过关。
 *
 * <p>全程 mock，<b>0 次真实 API 调用</b>；不连库、不启 Spring 容器。
 */
@ExtendWith(MockitoExtension.class)
class ResumeParseServiceImplT167Test {

    /** 假的 Key。真 key 永远不会出现在测试里（T81：仓库里不得有 key 字面量）。 */
    private static final String FAKE_API_KEY = "unit-test-not-a-real-key";

    private static final Long RESUME_ID = 1L;

    @Mock
    private ResumeMapper resumeMapper;
    @Mock
    private ResumeEducationMapper resumeEducationMapper;
    @Mock
    private ResumeWorkExperienceMapper resumeWorkExperienceMapper;
    @Mock
    private ResumeSkillMapper resumeSkillMapper;
    @Mock
    private SkillTagMapper skillTagMapper;
    @Mock
    private ResumeTextExtractor textExtractor;
    @Mock
    private DeepSeekClient deepSeekClient;

    private ResumeParseProperties properties;
    private ResumeParseServiceImpl service;

    /**
     * MyBatis-Plus 的 {@code LambdaUpdateWrapper.eq(Resume::getId, ...)} 在拼 SQL 之前，
     * 要先从 {@code TableInfo} 缓存里把方法引用翻译成列名；这个缓存在真实启动时由 MyBatis 初始化，
     * 纯 Mockito 单测里没有，于是会抛
     * {@code can not find lambda cache for this entity}。
     *
     * <p>这跟 T167 的改动无关（老代码的 {@code updateParseState} 一直这么写），
     * 只是第一次有这个服务的单测才暴露出来。这里显式把四张表的 TableInfo 建好，
     * <b>不改生产代码</b>。
     */
    @BeforeAll
    static void initMybatisPlusTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> entity : List.of(Resume.class, ResumeEducation.class,
                ResumeWorkExperience.class, ResumeSkill.class)) {
            MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
            assistant.setCurrentNamespace("com.smartrecruit.resume.mapper");
            TableInfoHelper.initTableInfo(assistant, entity);
        }
    }

    @BeforeEach
    void setUp() {
        // 用真实配置对象（默认 enabled=true / 200 / 3），而不是 mock ——
        // 这样断言的就是线上默认行为，而不是"测试里自己编的默认值"。
        properties = new ResumeParseProperties();
        service = new ResumeParseServiceImpl(resumeMapper, resumeEducationMapper,
                resumeWorkExperienceMapper, resumeSkillMapper, skillTagMapper,
                textExtractor, deepSeekClient, properties);
        ReflectionTestUtils.setField(service, "apiKey", FAKE_API_KEY);
    }

    // ==================== 拒绝：0 次模型调用 ====================

    @ParameterizedTest(name = "非简历夹具不产生任何 AI 调用：{0}")
    @ValueSource(strings = {
            T167Fixtures.CONTRACT, T167Fixtures.QUOTATION, T167Fixtures.PAPER, T167Fixtures.NOTE})
    @DisplayName("合同/报价单/论文/便签：结构门挡下，deepSeekClient.parse 调用次数 = 0")
    void nonResumeFixtureNeverReachesModel(String fixture) {
        Resume resume = givenResume(T167Fixtures.read(fixture));

        service.parseAsync(RESUME_ID);

        // 工单第 2 条验收：拒的那些，调用次数必须是 0。
        // 这里显式把次数取出来断言（而不是只用 verifyNoInteractions），
        // 失败时能直接打印"到底调了几次"，方便排查是哪一层漏了。
        int modelCalls = mockingDetails(deepSeekClient).getInvocations().size();
        assertEquals(0, modelCalls, "结构门没挡住，deepSeekClient 被调用了 " + modelCalls + " 次");
        verifyNoInteractions(deepSeekClient);
        assertEquals(2, resume.getParseStatus(), "非简历必须落 parse_status=2");
        assertEquals(ResumeErrorCodes.NOT_RECOGNIZED,
                ResumeErrorCodes.codeOf(resume.getErrorMessage()),
                "错误码必须是 RESUME_NOT_RECOGNIZED，前端靠它显示「未识别」");
        String reason = ResumeErrorCodes.textOf(resume.getErrorMessage());
        assertNotNull(reason);
        assertFalse(reason.isBlank(), "失败文案不能为空 —— 用户要知道为什么");
        // 不写半条：主表不更新，三张明细表一行不插
        verify(resumeMapper, never()).updateById(any(Resume.class));
        verifyNoInteractions(resumeEducationMapper, resumeWorkExperienceMapper, resumeSkillMapper);
    }

    @Test
    @DisplayName("结构门在 Key 检查之前：没配 Key 的合同文件也不该报「服务暂不可用」")
    void structureGateRunsBeforeApiKeyCheck() {
        ReflectionTestUtils.setField(service, "apiKey", "");
        Resume resume = givenResume(T167Fixtures.read(T167Fixtures.CONTRACT));

        service.parseAsync(RESUME_ID);

        String reason = ResumeErrorCodes.textOf(resume.getErrorMessage());
        assertEquals(ResumeErrorCodes.NOT_RECOGNIZED, ResumeErrorCodes.codeOf(resume.getErrorMessage()));
        assertFalse(reason.contains("暂不可用"),
                "真正的问题是文件不是简历，不该拿配置问题糊用户：" + reason);
        verifyNoInteractions(deepSeekClient);
    }

    @Test
    @DisplayName("没配 Key + 真简历：仍是「服务暂不可用」（T106 行为不许回退）")
    void blankApiKeyStillFailsFast() {
        ReflectionTestUtils.setField(service, "apiKey", "");
        Resume resume = givenResume(T167Fixtures.read(T167Fixtures.REAL_RESUME));

        service.parseAsync(RESUME_ID);

        assertEquals(2, resume.getParseStatus());
        assertTrue(ResumeErrorCodes.textOf(resume.getErrorMessage()).contains("暂不可用"),
                "实际：" + resume.getErrorMessage());
        verifyNoInteractions(deepSeekClient);
    }

    // ==================== 通过：字段回归 ====================

    @ParameterizedTest(name = "真简历照旧解析成功：{0}")
    @ValueSource(strings = {T167Fixtures.REAL_RESUME, T167Fixtures.REAL_RESUME_FRESH})
    @DisplayName("真简历（含应届生）：模型被调用 1 次，字段落库与改动前一致")
    void realResumeParsedAsBefore(String fixture) {
        Resume resume = givenResume(T167Fixtures.read(fixture));
        stubModelReturns(resumeResult());
        // 技能落库要拿 skill_tag 的 id；给一个固定 id，让 resume_skill 插入是真实形态
        SkillTag javaTag = new SkillTag();
        javaTag.setId(7L);
        javaTag.setTagName("Java");
        when(skillTagMapper.selectOne(any())).thenReturn(javaTag);

        service.parseAsync(RESUME_ID);

        verify(deepSeekClient, times(1)).parse(anyString(), anyString(), eq(FAKE_API_KEY));
        assertEquals(1, resume.getParseStatus(), "解析失败原因：" + resume.getErrorMessage());
        assertNull(resume.getErrorMessage(), "成功时不许残留失败原因");

        // 回归断言：这 6 个字段的落库口径与 T167 之前完全一致
        assertEquals("张伟", resume.getFullName());
        assertEquals("zhangwei@163.com", resume.getEmail());
        // "+86 138 0013 8000" → 只留数字并取后 11 位（列宽 varchar(11)）
        assertEquals("13800138000", resume.getPhone());
        assertEquals("深圳", resume.getExpectedCity());
        assertEquals("18K-25K", resume.getExpectedSalary());
        assertEquals("5 年 Java 后端经验", resume.getSummary());

        verify(resumeMapper).updateById(resume);
        verify(resumeEducationMapper).insert(any(ResumeEducation.class));
        verify(resumeWorkExperienceMapper).insert(any(ResumeWorkExperience.class));
        verify(resumeSkillMapper).insert(any(ResumeSkill.class));
    }

    @Test
    @DisplayName("模型判 isResume=false：不许落库，即使它自己手滑填了字段")
    void modelJudgedNotResume() {
        Resume resume = givenResume(T167Fixtures.read(T167Fixtures.REAL_RESUME));
        AiResumeParseResult parsed = new AiResumeParseResult();
        parsed.setIsResume(false);
        parsed.setDocumentType("contract");
        parsed.setRejectReason("含甲乙方权利义务条款，是劳动合同");
        // 故意填上字段：服务端必须按 isResume=false 全部丢弃，不能"有字段就当简历"
        parsed.setFullName("周建国");
        parsed.setPhone("13902456789");
        stubModelReturns(parsed);

        service.parseAsync(RESUME_ID);

        assertEquals(2, resume.getParseStatus());
        assertEquals(ResumeErrorCodes.NOT_RECOGNIZED, ResumeErrorCodes.codeOf(resume.getErrorMessage()));
        String reason = ResumeErrorCodes.textOf(resume.getErrorMessage());
        assertTrue(reason.contains("documentType=contract"), "原因要带 documentType：" + reason);
        assertTrue(reason.contains("合同"), "documentType 要翻成人话：" + reason);
        assertTrue(reason.contains("含甲乙方权利义务条款"), "要带上模型给的理由：" + reason);

        assertNull(resume.getFullName(), "模型判非简历时不许把甲方联系人写成姓名");
        assertNull(resume.getPhone());
        verify(resumeMapper, never()).updateById(any(Resume.class));
        verifyNoInteractions(resumeEducationMapper, resumeWorkExperienceMapper, resumeSkillMapper);
    }

    // ==================== 开关与阈值 ====================

    @Test
    @DisplayName("开关关掉 = 退回旧行为：合同照样送去模型（证明可回滚）")
    void gateDisabledFallsBackToLegacyBehavior() {
        properties.getStructureGate().setEnabled(false);
        Resume resume = givenResume(T167Fixtures.read(T167Fixtures.CONTRACT));
        // 模型对合同返回全空 —— 由老的闸门二（hasAnyResumeContent）兜底拒掉
        stubModelReturns(new AiResumeParseResult());

        service.parseAsync(RESUME_ID);

        verify(deepSeekClient, times(1)).parse(anyString(), anyString(), eq(FAKE_API_KEY));
        assertEquals(2, resume.getParseStatus());
        assertEquals(ResumeErrorCodes.NOT_RECOGNIZED, ResumeErrorCodes.codeOf(resume.getErrorMessage()));
        assertTrue(ResumeErrorCodes.textOf(resume.getErrorMessage()).contains("没有识别到姓名"),
                "关掉新门后应由闸门二给出老文案：" + resume.getErrorMessage());
        verify(resumeMapper, never()).updateById(any(Resume.class));
    }

    @Test
    @DisplayName("阈值从配置读：minChars=20 时同一份短简历可以被送去解析")
    void configuredThresholdsAreHonoured() {
        properties.setMinChars(20);
        properties.setMinSectionHits(2);
        String shortResume = """
                王小明  13800138000
                教育背景  某某学院 大专 2023.09-2026.06
                专业技能  熟悉 Java 基础
                自我评价  认真
                """;
        Resume resume = givenResume(shortResume);
        stubModelReturns(resumeResult());

        service.parseAsync(RESUME_ID);

        verify(deepSeekClient, times(1)).parse(anyString(), anyString(), eq(FAKE_API_KEY));
        assertEquals(1, resume.getParseStatus(), "解析失败原因：" + resume.getErrorMessage());
    }

    // ==================== 工具 ====================

    /** 造一份待解析简历，并让"取库"/"提正文"两步返回预期值。 */
    private Resume givenResume(String text) {
        Resume resume = new Resume();
        resume.setId(RESUME_ID);
        resume.setUserId(9L);
        resume.setFileUrl("C:/tmp/t167-fixture.pdf");
        resume.setParseStatus(0);
        when(resumeMapper.selectById(RESUME_ID)).thenReturn(resume);
        when(textExtractor.extract(any(Path.class))).thenReturn(text);
        return resume;
    }

    private void stubModelReturns(AiResumeParseResult result) {
        when(deepSeekClient.parse(anyString(), anyString(), eq(FAKE_API_KEY))).thenReturn(result);
    }

    /** 一份"模型正常解析真简历"的返回，字段值固定，便于回归比对。 */
    private static AiResumeParseResult resumeResult() {
        AiResumeParseResult p = new AiResumeParseResult();
        p.setFullName("张伟");
        p.setEmail("zhangwei@163.com");
        p.setPhone("+86 138 0013 8000");
        p.setSummary("5 年 Java 后端经验");
        p.setExpectedCity("深圳");
        p.setExpectedSalary("18K-25K");
        p.setSkills(new ArrayList<>(List.of("Java", "Spring Boot")));

        AiResumeParseResult.Education e = new AiResumeParseResult.Education();
        e.setSchoolName("华南理工大学");
        e.setDegree("本科");
        e.setMajor("软件工程");
        e.setDuration("2015.09-2019.06");
        p.setEducations(new ArrayList<>(List.of(e)));

        AiResumeParseResult.WorkExperience w = new AiResumeParseResult.WorkExperience();
        w.setCompanyName("深圳市云启科技有限公司");
        w.setPosition("Java 高级开发工程师");
        w.setDuration("2021.07-至今");
        p.setWorkExperiences(new ArrayList<>(List.of(w)));
        return p;
    }
}

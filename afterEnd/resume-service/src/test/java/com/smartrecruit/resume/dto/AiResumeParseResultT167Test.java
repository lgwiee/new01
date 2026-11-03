package com.smartrecruit.resume.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T167：{@code isResume / documentType / rejectReason} 三个新字段的兼容契约。
 *
 * <p>为什么要专门测：这三个字段是**从模型返回的 JSON 里反序列化**出来的，
 * 而模型的输出并不受我们控制 —— 它可能漏答、可能返回 null。
 * 一旦"漏答"被当成 false，每一份真简历都会被判成"不是简历"，
 * 这比原来的问题（把合同当简历）更致命：用户传对了文件也用不了。
 *
 * <p>所以这里的断言只有一个口径：<b>拿不到就按 true 处理</b>。
 */
class AiResumeParseResultT167Test {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("模型完全没返回 isResume（老提示词/漏答）→ 按简历处理，向后兼容")
    void missingFlagDefaultsToResume() throws Exception {
        AiResumeParseResult r = mapper.readValue(
                "{\"fullName\":\"张三\",\"skills\":[\"Java\"]}", AiResumeParseResult.class);
        assertTrue(r.resumeFlagOrTrue(), "缺字段必须视为 true，否则会误杀真简历");
        assertTrue(r.getIsResume(), "字段本身的默认值也是 TRUE");
        assertEquals("张三", r.getFullName());
        assertEquals("resume", r.documentTypeOrDefault(), "没给类型时按 resume");
    }

    @Test
    @DisplayName("isResume 显式返回 null → 仍按简历处理（不能因 null 变成 false）")
    void nullFlagDefaultsToResume() throws Exception {
        AiResumeParseResult r = mapper.readValue(
                "{\"isResume\":null,\"documentType\":null}", AiResumeParseResult.class);
        assertTrue(r.resumeFlagOrTrue());
        assertEquals("resume", r.documentTypeOrDefault());
    }

    @Test
    @DisplayName("isResume=false → 判非简历，并带出 documentType / rejectReason")
    void explicitFalseIsHonoured() throws Exception {
        AiResumeParseResult r = mapper.readValue("""
                {"isResume":false,"documentType":"contract","rejectReason":"含甲乙方权利义务条款",
                 "fullName":"","email":"","phone":"","skills":[],"educations":[],"workExperiences":[]}
                """, AiResumeParseResult.class);
        assertFalse(r.resumeFlagOrTrue());
        assertEquals("contract", r.documentTypeOrDefault());
        assertEquals("含甲乙方权利义务条款", r.getRejectReason());
        assertTrue(r.getSkills().isEmpty(), "非简历时字段必须为空 —— 提示词已强制，这里核对反序列化没丢");
    }

    @Test
    @DisplayName("新字段不影响老字段解析，且不会多出内部辅助方法对应的 JSON key")
    void helperMethodsAreNotSerialized() throws Exception {
        AiResumeParseResult r = mapper.readValue("{\"isResume\":true,\"fullName\":\"李四\"}",
                AiResumeParseResult.class);
        String json = mapper.writeValueAsString(r);
        assertTrue(json.contains("\"isResume\""), json);
        assertFalse(json.contains("resumeFlagOrTrue"), "辅助方法不能被当成属性：" + json);
        assertFalse(json.contains("documentTypeOrDefault"), "辅助方法不能被当成属性：" + json);
    }
}

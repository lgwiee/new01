package com.smartrecruit.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.audit.entity.AdminAuditLog;
import com.smartrecruit.common.audit.mapper.AdminAuditMapper;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import com.smartrecruit.common.utils.JwtUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T217 验收⑤：审计接口 admin 200 / 普通用户 403 / 返回体没有 params。
 *
 * <p>把 {@link AdminOnlyAuthFilter} 真的挂到 MockMvc 上，而不是只测 Controller ——
 * 权限是 Filter 给的，不挂就测不出 403。
 */
@ExtendWith(MockitoExtension.class)
class AdminAuditLogControllerT217Test {

    @Mock
    private AdminAuditMapper auditMapper;

    @BeforeAll
    static void initJwt() {
        // 必须与同模块已有的 TitleFilterRuleControllerT216Test 用同一把测试密钥：
        // JwtUtils 拒绝在同一 JVM 内被不同密钥二次初始化（防运行时换锁），
        // 两把不同的密钥会让先跑的那个测试在 @BeforeAll 直接失败。
        JwtUtils.init("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", null);
    }

    private MockMvc mvc() {
        return MockMvcBuilders
                .standaloneSetup(new AdminAuditLogController(auditMapper))
                .addFilters(new AdminOnlyAuthFilter(new ObjectMapper(),
                        List.of(AdminOnlyAuthFilter.rule("*", "/api/admin/**"))))
                .build();
    }

    private void stubMapper() {
        AdminAuditLog row = new AdminAuditLog();
        row.setId(1L);
        row.setOperatorId(42L);
        row.setOperatorName("admin-dsh");
        row.setAction("ANNOUNCEMENT_SEND");
        row.setLevel("D");
        row.setTargetType("ANNOUNCEMENT");
        row.setTargetId("5");
        row.setResult("SUCCESS");
        row.setParams("{\"password\":\"must-not-leak\"}"); // 就算实体里有，也绝不能出现在响应里
        row.setCreatedAt(LocalDateTime.of(2026, 11, 24, 15, 0, 0));

        given(auditMapper.count(any(), any(), any(), any(), any(), any())).willReturn(1L);
        given(auditMapper.page(any(), any(), any(), any(), any(), any(), anyLong(), anyInt())).willReturn(List.of(row));
    }

    @Test
    @DisplayName("admin token：200，分页结构正确，返回体无 params")
    void adminCanReadWithoutParams() throws Exception {
        stubMapper();
        String adminToken = JwtUtils.generateToken(42L, "admin-dsh", "1");

        mvc().perform(get("/api/admin/audit-logs")
                        .header(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + adminToken)
                        .param("action", "ANNOUNCEMENT_SEND")
                        .param("from", "2026-11-24")
                        .param("to", "2026-11-25")
                        .param("page", "1").param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.records[0].id").value(1))
                .andExpect(jsonPath("$.data.records[0].operatorName").value("admin-dsh"))
                .andExpect(jsonPath("$.data.records[0].targetId").value("5"))
                .andExpect(jsonPath("$.data.records[0].params").doesNotExist());

        ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(auditMapper).count(any(), any(), any(), any(), from.capture(), any());
        assertThat(from.getValue().getHour()).isZero(); // 纯日期 from 取当天 00:00
    }

    @Test
    @DisplayName("targetId 过滤透传到 mapper（验收计划 A07 要按目标 ID 查）")
    void targetIdFilterIsPassedThrough() throws Exception {
        stubMapper();
        String adminToken = JwtUtils.generateToken(42L, "admin-dsh", "1");

        mvc().perform(get("/api/admin/audit-logs")
                        .header(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + adminToken)
                        .param("action", "JOB_STATUS_UPDATE")
                        .param("targetId", "2296"))
                .andExpect(status().isOk());

        verify(auditMapper).count(any(), any(), any(), eq(2296L), any(), any());
        verify(auditMapper).page(any(), any(), any(), eq(2296L), any(), any(), anyLong(), anyInt());
    }

    @Test
    @DisplayName("operatorName 模糊过滤透传到 mapper（验收按操作者查）")
    void operatorNameFilterIsPassedThrough() throws Exception {
        stubMapper();
        String adminToken = JwtUtils.generateToken(42L, "admin-dsh", "1");

        mvc().perform(get("/api/admin/audit-logs")
                        .header(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + adminToken)
                        .param("operatorName", "qa-admin"))
                .andExpect(status().isOk());

        verify(auditMapper).count(any(), any(), eq("qa-admin"), any(), any(), any());
    }

    @Test
    @DisplayName("普通用户 token：403")
    void normalUserIsForbidden() throws Exception {
        String userToken = JwtUtils.generateToken(7L, "seeker", "0");

        mvc().perform(get("/api/admin/audit-logs")
                        .header(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + userToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("无 token：401")
    void anonymousIsUnauthorized() throws Exception {
        mvc().perform(get("/api/admin/audit-logs"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }
}

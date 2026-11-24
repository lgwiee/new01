package com.smartrecruit.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.mapper.TitleFilterRuleAdminMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.common.utils.TitleFilterRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T216：规则清单接口返回字段 + 鉴权边界。
 *
 * <p>鉴权用真实的 {@link AdminOnlyAuthFilter}（common 那份）与 admin-service 的
 * {@code * /api/admin/**} 规则，不发 HTTP、不重启服务 —— 服务进程由 DSH 管理。
 */
class TitleFilterRuleControllerT216Test {

    private static final String TEST_SECRET =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @BeforeAll
    static void initJwt() {
        JwtUtils.init(TEST_SECRET, 3_600_000L);
    }

    @Test
    @DisplayName("admin 200：返回 15 条，且六字段齐全")
    void adminGetsAllRules() {
        TitleFilterRuleAdminMapper mapper = mock(TitleFilterRuleAdminMapper.class);
        when(mapper.listAllRules()).thenReturn(fifteenRules());

        Result<List<TitleFilterRule>> resp = new TitleFilterRuleController(mapper).list();

        assertEquals(200, resp.getCode());
        assertEquals(15, resp.getData().size());
        TitleFilterRule first = resp.getData().get(0);
        assertNotNull(first.getId());
        assertNotNull(first.getPattern());
        assertNotNull(first.getMatchType());
        assertNotNull(first.getAction());
        assertNotNull(first.getEnabled());
        assertNotNull(first.getNote());
    }

    @Test
    @DisplayName("AdminOnlyAuthFilter：管理员放行，普通用户 403，无 token 401")
    void adminOnlyFilterGuardsTheEndpoint() throws Exception {
        AdminOnlyAuthFilter filter = new AdminOnlyAuthFilter(new ObjectMapper(), List.of(
                AdminOnlyAuthFilter.rule("*", "/api/admin/**")));

        assertEquals(200, filter(bearer("1")).getStatus(), "管理员应放行");
        assertEquals(403, filter(bearer("0")).getStatus(), "求职者必须 403");
        assertEquals(401, filter(null).getStatus(), "无 token 必须 401");
    }

    private MockHttpServletResponse filter(String authHeader) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/title-filter-rules");
        if (authHeader != null) {
            request.addHeader(JwtUtils.HEADER_NAME, authHeader);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        new AdminOnlyAuthFilter(new ObjectMapper(), List.of(
                AdminOnlyAuthFilter.rule("*", "/api/admin/**")))
                .doFilter(request, response, new MockFilterChain());
        return response;
    }

    private static String bearer(String role) {
        return "Bearer " + JwtUtils.generateToken(1L, "tester-" + role, role);
    }

    private static List<TitleFilterRule> fifteenRules() {
        List<TitleFilterRule> rules = new ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            TitleFilterRule r = new TitleFilterRule();
            r.setId((long) i);
            r.setPattern("pattern-" + i);
            r.setMatchType("contains");
            r.setAction("flag");
            r.setEnabled(1);
            r.setNote("T201 初始规则");
            rules.add(r);
        }
        return rules;
    }
}

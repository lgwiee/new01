package com.smartrecruit.job.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.security.UserStatusChecker;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.job.config.SecurityConfig;
import com.smartrecruit.job.service.JobService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class IndustryDistributionControllerTest {
    private static final String URL = "/api/job/admin/industry-distribution";
    private static final String SEEKER = "seeker-token";
    private static final String ADMIN = "admin-token";
    private MockedStatic<JwtUtils> jwt;

    @BeforeEach
    void stubTokenClaims() {
        jwt = mockStatic(JwtUtils.class);
        jwt.when(() -> JwtUtils.getUserId(null)).thenReturn(null);
        jwt.when(() -> JwtUtils.getUserId(SEEKER)).thenReturn(24L);
        jwt.when(() -> JwtUtils.getRole(SEEKER)).thenReturn("0");
        jwt.when(() -> JwtUtils.getUserId(ADMIN)).thenReturn(42L);
        jwt.when(() -> JwtUtils.getRole(ADMIN)).thenReturn("1");
    }

    @AfterEach
    void releaseTokenClaims() {
        jwt.close();
    }

    private MockMvc mvc() {
        JobService jobs = mock(JobService.class);
        when(jobs.industryDistribution()).thenReturn(List.of(Map.of("name", "计算机软件", "value", 10)));
        var filter = new SecurityConfig().adminOnlyAuthFilter(new ObjectMapper(), null);
        return standaloneSetup(new JobIndustryController(jobs, ignored -> UserStatusChecker.Status.ACTIVE))
                .addFilters(filter).build();
    }

    @Test
    void anonymousCannotReadIndustryDistribution() throws Exception {
        mvc().perform(get(URL)).andExpect(status().isUnauthorized());
    }

    @Test
    void seekerCannotReadIndustryDistribution() throws Exception {
        mvc().perform(get(URL).header(JwtUtils.HEADER_NAME, "Bearer " + SEEKER))
                .andExpect(status().isForbidden());
    }

    @Test
    void anonymousHeadRequestAlsoRequiresAuthentication() throws Exception {
        mvc().perform(head(URL)).andExpect(status().isUnauthorized());
    }

    @Test
    void handlerChecksAdminRoleIndependentlyOfFilters() throws Exception {
        JobService jobs = mock(JobService.class);
        var controller = new JobIndustryController(jobs, ignored -> UserStatusChecker.Status.ACTIVE);
        standaloneSetup(controller).build()
                .perform(get(URL).header(JwtUtils.HEADER_NAME, "Bearer " + SEEKER))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void handlerDoesNotReturnCountsForDisabledAdministrator() throws Exception {
        JobService jobs = mock(JobService.class);
        var controller = new JobIndustryController(jobs, ignored -> UserStatusChecker.Status.DISABLED);
        standaloneSetup(controller).build()
                .perform(get(URL).header(JwtUtils.HEADER_NAME, "Bearer " + ADMIN))
                .andExpect(jsonPath("$.code").value(606))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void adminGetsIndustryCounts() throws Exception {
        mvc().perform(get(URL).header(JwtUtils.HEADER_NAME, "Bearer " + ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("计算机软件"))
                .andExpect(jsonPath("$.data[0].value").value(10));
    }
}

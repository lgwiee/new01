package com.smartrecruit.job.controller;

import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.budget.dto.BudgetOverview;
import com.smartrecruit.job.budget.dto.BudgetSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/**
 * T168 契约测试：{@code GET /api/job/admin/crawl-budget} 的<b>响应形状</b>。
 *
 * <h3>为什么这条要用 MockMvc 而不是只测 service</h3>
 * 这条接口的验收要求是"<b>旧字段仍在</b>"+"<b>按平台数组</b>"两件事同时成立。
 * 前者是"别把老前端搞白屏"，后者是新功能 —— 两者中任何一个在序列化层丢掉
 * （比如 DTO 字段名改了、或者被 {@code @JsonIgnore} 吞了），service 单测都发现不了，
 * 只有"真的发一次 HTTP 请求看 JSON"能发现。
 *
 * <p>它也是唯一能在<b>不重启 8083/8085</b> 的前提下验证接口契约的办法：
 * 用 standaloneSetup 起的是一条不占端口的测试 MVC 链，不注册 Nacos、不碰真实服务。
 */
class CrawlBudgetControllerT168Test {

    private CrawlBudgetService crawlBudgetService;

    @BeforeEach
    void setUp() {
        crawlBudgetService = mock(CrawlBudgetService.class);
    }

    @Test
    @DisplayName("GET 额度：顶层旧字段（取 boss）+ platforms 三条数组同时返回")
    void snapshotKeepsLegacyFieldsAndExposesPlatformArray() throws Exception {
        when(crawlBudgetService.overview(any())).thenReturn(overview());

        standaloneSetup(new CrawlBudgetController(crawlBudgetService)).build()
                .perform(get("/api/job/admin/crawl-budget"))
                .andExpect(status().isOk())
                // ① 旧字段：字面与改造前完全一致，老前端不改也能显示
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.platform").value("boss"))
                .andExpect(jsonPath("$.data.listPagesLimit").value(60))
                .andExpect(jsonPath("$.data.detailPagesLimit").value(150))
                .andExpect(jsonPath("$.data.listPagesUsed").value(37))
                .andExpect(jsonPath("$.data.detailPagesUsed").value(150))
                .andExpect(jsonPath("$.data.listPagesRemaining").value(23))
                .andExpect(jsonPath("$.data.detailPagesRemaining").value(0))
                .andExpect(jsonPath("$.data.enforcementEnabled").value(true))
                // ② 新字段：按平台数组，顺序固定 boss → liepin → zhilian
                .andExpect(jsonPath("$.data.platforms.length()").value(3))
                .andExpect(jsonPath("$.data.platforms[0].platform").value("boss"))
                .andExpect(jsonPath("$.data.platforms[0].platformLabel").value("BOSS直聘"))
                .andExpect(jsonPath("$.data.platforms[1].platform").value("liepin"))
                .andExpect(jsonPath("$.data.platforms[1].detailPagesLimit").value(300))
                .andExpect(jsonPath("$.data.platforms[2].platform").value("zhilian"))
                .andExpect(jsonPath("$.data.platforms[2].listPagesLimit").value(120));
    }

    private static BudgetOverview overview() {
        BudgetSnapshot boss = snapshot("boss", "BOSS直聘", 60, 150, 37, 150);
        BudgetSnapshot liepin = snapshot("liepin", "猎聘", 120, 300, 100, 200);
        BudgetSnapshot zhilian = snapshot("zhilian", "智联招聘", 120, 150, 0, 0);

        BudgetOverview overview = new BudgetOverview();
        overview.setUserId(54L);
        overview.setBudgetDate(LocalDate.now());
        overview.setPlatform("boss");
        overview.setListPagesLimit(boss.getListPagesLimit());
        overview.setDetailPagesLimit(boss.getDetailPagesLimit());
        overview.setListPagesUsed(boss.getListPagesUsed());
        overview.setDetailPagesUsed(boss.getDetailPagesUsed());
        overview.setListPagesRemaining(boss.getListPagesRemaining());
        overview.setDetailPagesRemaining(boss.getDetailPagesRemaining());
        overview.setEnforcementEnabled(true);
        overview.setPlatforms(List.of(boss, liepin, zhilian));
        return overview;
    }

    private static BudgetSnapshot snapshot(String platform, String label, int listLimit, int detailLimit,
                                          int listUsed, int detailUsed) {
        BudgetSnapshot s = new BudgetSnapshot();
        s.setUserId(54L);
        s.setBudgetDate(LocalDate.now());
        s.setPlatform(platform);
        s.setPlatformLabel(label);
        s.setListPagesLimit(listLimit);
        s.setDetailPagesLimit(detailLimit);
        s.setListPagesUsed(listUsed);
        s.setDetailPagesUsed(detailUsed);
        s.setListPagesRemaining(Math.max(0, listLimit - listUsed));
        s.setDetailPagesRemaining(Math.max(0, detailLimit - detailUsed));
        s.setEnforcementEnabled(true);
        return s;
    }
}

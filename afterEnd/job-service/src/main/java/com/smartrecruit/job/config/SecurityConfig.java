package com.smartrecruit.job.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * job-service 的「仅管理员」端点清单（T54/B）。
 *
 * <p><b>为什么要保护这四个</b>：它们<b>不在</b> {@code /api/admin/**} 前缀下，
 * 所以 T51 给 admin-service 加的那一道过滤器<b>管不到</b>它们。
 * 而管理端大盘 {@code /admin/dashboard}（页面 {@code views/admin/Dashboard.vue}）
 * 恰恰是<b>直接</b>调这四个接口取数的，不走 {@code /api/admin/**}。
 * 结果就是：T51 之后，求职者拿自己的 token 打开管理端大盘，
 * 采集概况 / 趋势 / 岗位类型分布 / 数据新鲜度<b>照样完整渲染</b>。
 *
 * <p><b>影响面自查结论（动手前做的，工单 §B 要求）</b>：
 * 全仓搜这四个路径，前端只有 {@code views/admin/Dashboard.vue} 在 import，
 * 求职端页面<b>没有任何一处</b>使用；后端除了 admin-service 的 {@code JobFeignClient}
 * （管理端聚合用）也没有别的调用方。所以加 role=1 不会打断求职端。
 *
 * <p><b>内部 Feign</b>：admin-service 的 {@code JobFeignClient} 会调前三个。
 * admin-service 已装 {@code FeignAuthPropagationInterceptor}，透传管理员自己的 token，
 * 所以 {@code GET /api/admin/dashboard} 这条链路照常。
 *
 * <p><b>{@code POST /api/job/ingest} 的特殊之处（T56 影响面自查结论）</b>：
 * 它有两个调用方 —— ① 管理端大盘 {@code Dashboard.vue} 的"粘贴文本导入"（浏览器，自带管理员 token）；
 * ② admin-service {@code CrawlTaskServiceImpl} 的采集编排。第 ② 个<b>不在请求线程里</b>：
 * 它在 {@code crawl-task} 单线程执行器中跑，{@code FeignAuthPropagationInterceptor}
 * 依赖的 {@code RequestContextHolder} 是 ThreadLocal，后台线程拿不到 ——
 * 所以光靠原有的"自动透传"救不了它，直接加 role=1 会把采集链路打成 401。
 * T56 的做法是：{@code /api/admin/spider/start} 在<b>请求线程</b>里把管理员 token 抓下来，
 * 显式传进后台任务，再由 {@code JobFeignClient.ingest} 以 {@code @RequestHeader} 带下去。
 * <b>没有伪造身份</b>：带过去的仍是发起任务那位管理员自己的 token，下游照样按 role=1 判。
 *
 * <p>判定逻辑在 {@link AdminOnlyAuthFilter}（common 模块），本类只声明路径。
 */
@Configuration
public class SecurityConfig {

    @Bean
    public AdminOnlyAuthFilter adminOnlyAuthFilter(ObjectMapper objectMapper) {
        return new AdminOnlyAuthFilter(objectMapper, List.of(
                // 采集概况：今日 / 本周 / 来源数 / 成功率
                AdminOnlyAuthFilter.rule("GET", "/api/job/crawl-summary"),
                // 最近 N 天每日入库量
                AdminOnlyAuthFilter.rule("GET", "/api/job/crawl-stats"),
                // 岗位类型分布
                AdminOnlyAuthFilter.rule("GET", "/api/job/type-distribution"),
                // 数据新鲜度分布（T23/P0）
                AdminOnlyAuthFilter.rule("GET", "/api/job/freshness-stats"),
                // T54/C-2：管理端岗位列表。泄露的是岗位不是 PII，风险等级低于 C-1，
                // 但它是"管理端才该用的接口"，求职者没有理由调用，顺手收掉。
                // 使用方只有管理端页面 JobManage.vue（getJobManageList），求职端不用。
                AdminOnlyAuthFilter.rule("GET", "/api/job/admin/list"),

                // ===== T56：三条此前完全不读 Authorization 的写操作 =====
                // 它们的 Controller 方法签名里连 HttpServletRequest 都没有，
                // 所以"忘记写校验"不是意外，而是从来没写过。挂 Filter 兜住：
                // 以后 job-service 新增的 DELETE/PUT 端点，只要路径落在这两条
                // 规则里就被自动保护，不依赖写代码的人记得。

                // 删除岗位（不可逆）。前端唯一使用方：JobManage.vue 的 deleteJob。
                AdminOnlyAuthFilter.rule("DELETE", "/api/job/*"),
                // 岗位上下线。前端唯一使用方：JobManage.vue 的 updateJobStatus。
                AdminOnlyAuthFilter.rule("PUT", "/api/job/*/status"),
                // 采集/导入入库：既能向库里灌数据，也能触发一次真实采集。
                // 调用方共两处，详见本类 javadoc（后台采集线程那份已显式透传 token）。
                AdminOnlyAuthFilter.rule("POST", "/api/job/ingest")
        ));
    }
}

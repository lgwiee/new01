package com.smartrecruit.job.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import com.smartrecruit.common.security.LoginRequiredAuthFilter;
import com.smartrecruit.common.security.UserStatusChecker;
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
    public AdminOnlyAuthFilter adminOnlyAuthFilter(ObjectMapper objectMapper,
                                                   UserStatusChecker userStatusChecker) {
        return new AdminOnlyAuthFilter(objectMapper, List.of(
                // 采集概况：今日 / 本周 / 来源数 / 成功率
                AdminOnlyAuthFilter.rule("GET", "/api/job/crawl-summary"),
                // 最近 N 天每日入库量
                AdminOnlyAuthFilter.rule("GET", "/api/job/crawl-stats"),
                // 岗位类型分布
                AdminOnlyAuthFilter.rule("GET", "/api/job/type-distribution"),
                AdminOnlyAuthFilter.rule("GET", "/api/job/admin/industry-distribution"),
                AdminOnlyAuthFilter.rule("HEAD", "/api/job/admin/industry-distribution"),
                // 数据新鲜度分布（T23/P0）
                AdminOnlyAuthFilter.rule("GET", "/api/job/freshness-stats"),
                // T54/C-2：管理端岗位列表。泄露的是岗位不是 PII，风险等级低于 C-1，
                // 但它是"管理端才该用的接口"，求职者没有理由调用，顺手收掉。
                // 使用方只有管理端页面 JobManage.vue（getJobManageList），求职端不用。
                AdminOnlyAuthFilter.rule("GET", "/api/job/admin/list"),
                // T96：管理端「数据质量」卡片。它统计的是全库岗位的完整度，
                // 求职者没有任何理由调用它；调用方只有 admin-service 的
                // GET /api/admin/data-quality（管理员 token 由
                // FeignAuthPropagationInterceptor 在请求线程里透传过来）。
                AdminOnlyAuthFilter.rule("GET", "/api/job/admin/data-quality"),

                // ===== T56：三条此前完全不读 Authorization 的写操作 =====
                // 它们的 Controller 方法签名里连 HttpServletRequest 都没有，
                // 所以"忘记写校验"不是意外，而是从来没写过。挂 Filter 兜住：
                // 以后 job-service 新增的 DELETE/PUT 端点，只要路径落在这两条
                // 规则里就被自动保护，不依赖写代码的人记得。

                // 删除岗位（不可逆）。前端唯一使用方：JobManage.vue 的 deleteJob。
                AdminOnlyAuthFilter.rule("DELETE", "/api/job/*"),
                // 岗位上下线。前端唯一使用方：JobManage.vue 的 updateJobStatus。
                AdminOnlyAuthFilter.rule("PUT", "/api/job/*/status"),
                // T102：采集器的两条上报（详情打不开 / 详情还在）。
                // 它们直接决定岗位**对公众可见不可见**，与上下线同级，所以同口径收口。
                // 调用方是 Python 采集器的 JD 回填脚本（用管理员 token）。
                AdminOnlyAuthFilter.rule("POST", "/api/job/*/miss"),
                AdminOnlyAuthFilter.rule("POST", "/api/job/*/seen"),
                // 采集/导入入库：既能向库里灌数据，也能触发一次真实采集。
                // 调用方共两处，详见本类 javadoc（后台采集线程那份已显式透传 token）。
                AdminOnlyAuthFilter.rule("POST", "/api/job/ingest"),

                // ===== T92：可信度回填 =====
                // 它会对全表岗位跑一遍评估并写库，是纯运维动作 ——
                // 没有任何理由让求职者触发，也不该被当成"读接口"匿名访问。
                AdminOnlyAuthFilter.rule("POST", "/api/job/admin/backfill-credibility"),

                // ===== T76：黑名单刷新 =====
                // 它是本服务里为数不多"会出网"的端点（下载两份公开 feed 并覆盖本地缓存）。
                // 单次本身不花钱、不消耗任何账号额度，但**没有理由让普通求职者触发它**：
                // 一是无谓占带宽，二是缓存文件是全站共用的判定依据，
                // "谁能改这份数据"就该跟"谁能改库"同级 —— 所以按管理员收口。
                // 注意：检查本身（GET /api/job/link-check）不出网，只需登录，不在此列。
                AdminOnlyAuthFilter.rule("POST", "/api/job/link-check/refresh"),

                // ===== T107：管理端「标注核实」队列 =====
                // 这一组端点会改**岗位可见性**（确认下架 → status=0 并写 offline_reason）、
                // 写用户封禁（banned_until，最长到 9999-12-31）、发站内通知，
                // 权限等级与 PUT /api/job/*/status 同级，必须 admin-only。
                //
                // 为什么用 ** 一次覆盖整组，而不是像上面那样逐条登记：
                // 它们属于**同一个功能**（list / stats / {id} / confirm-offline / reject / ignore / unban），
                // 逐条登记意味着以后新增一个动作（比如"批量确认"）时，
                // 忘登记就等于开了一扇匿名可写的窗 —— 而这扇窗不会报错。
                // 反过来，用户端的 POST/GET /api/job/{jobId}/offline-report **不在**这条规则里
                // （路径段数不同，AntPathMatcher 不会误命中），它只需登录，由下面的 LoginRequiredAuthFilter 兜。
                AdminOnlyAuthFilter.rule("*", "/api/job/admin/offline-report/**"),

                // ===== T112/B：存量 JD 批量回填 =====
                // 它会**出网**（调采集端逐条打详情），消耗的是 BOSS 账号的风控额度 ——
                // 这跟"钱"是同一类稀缺资源：撞上 code 35/36 要停 30 分钟以上，
                // 期间连正常采集都做不了。所以它比普通写接口更需要管理员口径：
                // 求职者一个 curl 就能把账号打到限流，代价却由全体用户承担。
                //
                // 只登记 POST + 精确路径：这条路径没有子路径，用 * 反而会把它将来的
                // "查询进度"之类只读端点一起收成管理员（那未必需要）。
                // 管理端入口在 admin-service（/api/admin/jobs/backfill-jd），
                // 它经 Feign 转发到这里并透传管理员 token，所以这条规则不会挡住正常链路。
                AdminOnlyAuthFilter.rule("POST", "/api/job/admin/jobs/backfill-jd"),

                // ===== T113：回填任务的进度查询 =====
                // 上面那段注释当时留了个问题："查询进度该不该算管理员？" —— T113 加了
                // GET /api/job/admin/jobs/backfill-jd/{taskId}，现在要回答它。
                //
                // 结论：**算**。它返回的不只是几个计数，还有 items[]（每条 job.id +
                // 处理结果 + "该岗位可能已下架"这类判断），等于把"哪些岗位补不到"摊开给
                // 调用方看；而且它就在 /api/job/admin/** 下 —— 按本服务的惯例，
                // 落在这个前缀下的端点一律管理员口径，没有"只读所以放宽"的先例。
                //
                // 前端轮询走 admin-service 的 GET /api/admin/jobs/backfill-jd/{taskId}，
                // 同样是透传管理员 token，不受影响。
                AdminOnlyAuthFilter.rule("GET", "/api/job/admin/jobs/backfill-jd/*"),

                // ===== T147：每日采集页数额度（预占 / 结算 / 查余额 / 清扫）=====
                // 这四个端点决定"谁还能继续采集"：reserve 会扣掉当天的额度，
                // finish 会退回差额，sweep 会把悬着的预占单判死（额度不再退）。
                // 它们不直接出网，但**是出网的闸门** —— 权限等级与
                // POST /api/job/ingest、POST /api/job/admin/jobs/backfill-jd 同级。
                //
                // 为什么用 ** 一次覆盖整组：这属于同一个功能（查余额 / 预占 / 结算 / 清扫），
                // 逐条登记意味着以后加一个动作（比如"额度重置"）忘登记就等于开了扇匿名可写的窗，
                // 而这扇窗不会报错。调用方只有两处：admin-service 的采集编排（Feign 透传管理员 token）
                // 与管理端页面，都在会话里，没有后台无身份调用。
                AdminOnlyAuthFilter.rule("*", "/api/job/admin/crawl-budget/**")
        ), userStatusChecker);
    }

    /**
     * 「必须登录」闸门（T68/§B）：{@code /api/job/**} 全部要求有效身份，<b>白名单为空</b>。
     *
     * <p><b>本服务是本单"漏网"最集中的地方</b>。T54/B 只收掉了四个管理端统计接口 +
     * 三条写操作，剩下的读接口<b>整片是匿名可访问的</b>（实测 {@code GET /api/job/list}
     * 未登录返回 200 + 完整岗位数据）。挂上本闸门后一次收干净，清单如下：
     * <table border="1">
     *   <tr><th>端点</th><th>为什么该要求登录</th></tr>
     *   <tr><td>{@code GET /job/list}、{@code GET /job/detail/{id}}</td>
     *       <td>岗位列表/详情。工单 §B-5 明确：按"全收紧"口径应要求 token</td></tr>
     *   <tr><td>{@code GET /job/filter-options}</td>
     *       <td>筛选项字典；求职端 JobList 页在登录后才有意义</td></tr>
     *   <tr><td>{@code GET /job/employer-stats}、{@code GET /job/credibility-stats}、
     *       {@code GET /job/{id}/credibility}</td>
     *       <td>T19 招聘方身份 / 可信度分析结果，属业务数据</td></tr>
     *   <tr><td>{@code GET /job/refresh-candidates}、{@code POST /job/refresh}、
     *       {@code POST /job/{id}/status/sync}</td>
     *       <td>T23 重新采集计划；后两个是 POST（会写缓存/产生计划）</td></tr>
     *   <tr><td><b>{@code POST /job/{id}/verify-company}、{@code POST /job/verify-companies}</b></td>
     *       <td><b>最需要收的一对</b>：它们是<b>会消耗天眼AI 按次额度</b>的写操作
     *           （单条单家一次调用；{@code force=true} 时无视缓存重查）。
     *           匿名可调意味着<b>任何人刷新一下页面就能烧掉账号额度</b>，
     *           且属"用户付费资源"，风险等级高于本单其余任何一条读接口。</td></tr>
     *   <tr><td>{@code GET /job/verify-quota-note}</td>
     *       <td>额度说明文案；虽无害，但与上面两个同属 T29 一组，一并纳入</td></tr>
     * </table>
     *
     * <p><b>白名单为什么是空的（T71 §A 口径回撤）</b>：本白名单在 T69 曾放过 5 条 GET
     * （{@code /job/list}、{@code /job/filter-options}、{@code /job/detail/&#42;}、
     * {@code /job/&#42;/credibility}、{@code /job/verify-quota-note}），
     * 对应「游客可看职位列表 + 职位详情」这两页。<b>2026-10-10 用户以服务器负担为由撤销了这次放行</b>：
     *
     * <blockquote>「职位页就不应该向游客展示，它如果在服务器上，会有很大的负担」</blockquote>
     *
     * 支撑这个判断的是实测而不是感觉：首页 {@code Home.vue} <b>没有任何 {@code @/api} 引用</b>，
     * 真浏览器实测游客打开首页发出的 {@code /api} 请求数 = <b>0</b>
     * ⇒ <b>首页公开 = 零服务器负担</b>；而职位列表/详情<b>每次都是完整后端链路</b>
     * （网关 → JVM → SQL），匿名开放时可被脚本无限刷。
     * 所以本轮<b>只保留首页公开，白名单回到空</b> —— 即恢复 T68 原设计的
     * 「岗位服务没有『登录前必须能进的页』」。
     *
     * <p><b>撤回这 5 条 ≠ 降低保护面</b>：管理端统计、采集入库、工商核验
     * （会消耗天眼 AI 按次额度）、上下线与删除等写操作本来就在保护面里，一条未减；
     * 现在列表 / 详情 / 筛选项 / 可信度读接口也一并回到保护面内。
     *
     * <p><b>连带影响（前后端必须同批改）</b>：前端 {@code router/guards.js} 的
     * {@code publicRoutes} 已同步去掉 {@code JobList} / {@code JobDetail}（只留 {@code SeekerHome}）。
     * 只改前端不改这里 ⇒ 接口仍匿名可访问（门锁了窗还开着）；
     * 只改这里不改前端 ⇒ 游客点进职位列表会整页 401。两侧是同一件事的两半。
     *
     * <p><b>白名单为空也不许写成 {@code /api/job/&#42;&#42;} 来"放行"</b>：那会把上面整片管理端与写操作
     * 一起放出去。将来若要再放行某一页，必须逐条按「HTTP 方法 + 精确路径」声明。
     *
     * <p><b>内部 Feign 调用（逐个核对结论）</b>：
     * <ul>
     *   <li>match-service {@code JobFeignClient} → {@code GET /api/job/detail/{jobId}}、
     *       {@code GET /api/job/list}。调用点是 {@code /api/match/recommend|calculate|
     *       recommend/{id}/{jobId}}，全部在 Tomcat 请求线程里，且发起方在
     *       T62/T67 之后一律要求登录 ⇒ 拦截器能拿到并透传<b>调用者本人</b>的 token；</li>
     *   <li>admin-service {@code JobFeignClient} → 三个统计接口 + {@code /api/job/ingest}。
     *       统计接口在请求线程里透传管理员 token；{@code ingest} 跑在
     *       {@code crawl-task} 后台线程（拦截器拿不到请求上下文），已在 T56 由
     *       {@code AdminController#startSpider} 在请求线程里把管理员 token 抓下来显式传参
     *       （见 {@code CrawlTaskServiceImpl#ingest}）；</li>
     *   <li>job-service 自身<b>没有</b> {@code @Scheduled} 任务，不存在"后台线程自己调自己"的情况。</li>
     * </ul>
     * 所以本闸门不需要为内部调用开任何豁免通道 —— <b>内部调用本来就是有身份的</b>。
     */
    @Bean
    public LoginRequiredAuthFilter loginRequiredAuthFilter(ObjectMapper objectMapper,
                                                           UserStatusChecker userStatusChecker) {
        return new LoginRequiredAuthFilter(objectMapper,
                List.of(LoginRequiredAuthFilter.rule("*", "/api/**")),
                // T71 §A：白名单撤回为空 —— 用户以「服务器负担」为由撤销 T69 的游客放行，只留首页。
                // 首页 Home.vue 零接口调用（实测 /api 请求数 = 0），所以它公开不占任何保护面；
                // 而职位列表/详情每次都要走后端链路，匿名开放可被无限刷 ⇒ 一律要求登录。
                // 将来若要再放行某页，必须按「HTTP 方法 + 精确路径」逐条声明，不能写 /api/job/**。
                List.of(),
                userStatusChecker);
    }
}

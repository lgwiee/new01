package com.smartrecruit.common.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * 「必须登录」的通用过滤器（T68/§B）。
 *
 * <p><b>它和 {@link AdminOnlyAuthFilter} 是什么关系</b>：两者是<b>两道不同强度的闸门</b>。
 * {@code AdminOnlyAuthFilter} 要求 token 里 {@code role="1"}（仅管理员）；
 * 本类只要求 token 能解析出 {@code userId}（任何已登录用户都放行）。
 * 所以本类的判定<b>严格弱于</b>管理员闸门：一条路径同时命中两者时，
 * 本类先放行、再由管理员闸门决定 403 —— 这正是 {@code /api/admin/**}
 * 与 {@code /api/job/admin/list} 这类"先要登录、再要管理员"的端点应有的行为。
 *
 * <p><b>为什么要有它（本单的靶点）</b>：T51/T54/T56/T62/T67 一路修下来，
 * 鉴权是<b>逐个端点手写</b>在 Controller 里的 —— 于是必然有漏网：
 * 实测 {@code POST /api/resume/upload} 完全没读 Authorization，
 * 匿名请求越过鉴权一路走到 {@code INSERT INTO resume}，最后是
 * <b>数据库的 NOT NULL 约束</b>把它拦下的（巧合，不是安全控制）；
 * {@code GET /api/job/list}、{@code GET /api/resume/list}、{@code GET /api/application/options}
 * 等一批读接口同样是匿名 200。
 * 逐个补 Controller 校验等于把"记得写"当安全机制 —— 本类换一个口径：
 * <b>按路径声明保护面</b>，新增端点只要落在规则内就自动受保护。
 *
 * <p><b>为什么不干脆做在网关</b>（与 T51 对 admin 的结论一致）：
 * 网关不依赖 common，classpath 上没有 {@link JwtUtils}，要在网关校验就得给网关
 * 新增依赖；而且网关只能覆盖"经网关进来的"流量，<b>直连 8081-8085 时拦不住</b>
 * （六服务虽已只绑 127.0.0.1，但本机进程仍可直连）。放在各服务里，
 * 覆盖面与网关等价且更严。
 *
 * <p><b>校验规则</b>：
 * <ol>
 *   <li>请求方法与路径命中<b>白名单</b> → 直接放行（登录前必须能进的页，见各服务声明）；</li>
 *   <li>命中<b>保护面</b>且 {@code Authorization} 解析不出 userId → <b>真 HTTP 401</b>；</li>
 *   <li>命中<b>保护面</b>、userId 解析出来了、但该账号<b>已被禁用</b>（T222 ①，
 *       由 {@link UserStatusChecker} 判定）→ <b>真 HTTP 401 + 业务码 606</b>；
 *       "令牌没过期"不等于"这个账号还能用"，否则禁用只能等令牌自然过期才生效；</li>
 *   <li>其余 → 放行（继续交给可能存在的管理员闸门 / Controller 判定）。</li>
 * </ol>
 *
 * <p><b>为什么返回真 HTTP 401 而不是项目惯用的「HTTP 200 + body.code」</b>：
 * 与 {@code /api/admin/**} 保持同一口径。这里是安全边界而非业务分支，
 * 前端 {@code request.js} 的响应拦截器见到 HTTP 401 会清掉本地 token，
 * 正是"身份失效"该有的行为；body 里仍然带上与全站一致的 {@code code/message/data}，
 * 所以"看状态码"和"看业务码"两种客户端都能得到 401。
 *
 * <p><b>为什么不处理 OPTIONS</b>：浏览器的 CORS 预检（{@code OPTIONS}）
 * <b>按规范不携带 Authorization</b>，若把它也算进来，跨域页面会在预检阶段就吃到 401，
 * 连正常的带 token 请求都发不出去。本项目的预检实际由网关的
 * {@code CorsWebFilter} 短路处理（不会下发到服务），这里再放行一次是<b>双保险</b>：
 * 万一将来有人直连服务、或网关的 CORS 配置被改动，预检仍然不会被误杀。
 * 真请求（GET/POST/...）照样按上面三条判定，所以这不构成暴露面。
 *
 * <p><b>内部 Feign 调用怎么办（工单 §B-4 要求查清并说明）</b>：
 * 本单已逐个核对内部调用点，结论是<b>不需要新增通道</b>：
 * <ul>
 *   <li>match-service → resume/job/user：它的业务端点在 T62/T67 之后<b>全部要求登录</b>，
 *       发起方必然持有用户 token，由 {@code FeignAuthPropagationInterceptor}
 *       隐式透传下去（内部调用变得"有身份"）；</li>
 *   <li>admin-service → job/resume/user：由 admin 的同一个拦截器透传管理员 token；</li>
 *   <li>唯一在<b>后台线程</b>里发出的 Feign 调用是采集入库
 *       （{@code /api/job/ingest}），它已在 T56 由调用方在请求线程里显式抓取 token 传下去；</li>
 *   <li>唯一的 {@code @Scheduled} 任务是匹配服务的站内通知扫描，它<b>只读本服务自己的 mapper</b>，
 *       不发起任何 Feign 调用（已核 {@code NotificationServiceImpl}）。</li>
 * </ul>
 * 所以本类不引入"内部头/内网白名单"——<b>透传的始终是调用者本人的身份，
 * 下游权限没有被放宽</b>。这一条在交付报告里有逐点取证。
 *
 * <p><b>使用方式</b>（各服务的 {@code @Configuration} 里注册一个 bean）：
 * <pre>{@code
 * @Bean
 * public LoginRequiredAuthFilter loginRequiredAuthFilter(ObjectMapper om) {
 *     return new LoginRequiredAuthFilter(om,
 *         List.of(LoginRequiredAuthFilter.rule("*", "/api/**")),      // 保护面
 *         List.of(LoginRequiredAuthFilter.rule("POST", "/api/user/login")));  // 白名单
 * }
 * }</pre>
 */
@Slf4j
public class LoginRequiredAuthFilter extends OncePerRequestFilter implements Ordered {

    /**
     * 一条路径规则（HTTP 方法 + Ant 风格路径）。
     *
     * <p><b>为什么不复用 {@link AdminOnlyAuthFilter.Rule}</b>：两者形状相同，
     * 但承载的是<b>两种不同的授权语义</b>（"要管理员" vs "只要登录"）。
     * 共用一个 record 会让两个过滤器的语义耦合在一起 ——
     * 将来其中一个要加字段（例如限制来源网段），就得同时动另一个。
     * 一个 4 行的数据载体，重复的代价远低于耦合的代价。
     *
     * @param method  HTTP 方法大写（{@code POST}/{@code GET}…）；
     *                {@code null} 或 {@code "*"} 表示不限方法
     * @param pattern Ant 风格路径（{@code *} 单段、{@code **} 多段）
     */
    public record Rule(String method, String pattern) {
    }

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final ObjectMapper objectMapper;

    /** 保护面：命中的请求必须有有效身份。 */
    private final List<Rule> protectedRules;

    /** 白名单：登录前必须能进的端点（判定优先级高于保护面）。 */
    private final List<Rule> whitelistRules;

    /**
     * 「这个人现在还能不能用」的吊销检查（T222 ①）。
     *
     * <p>为 {@code null} 时退化为改前的行为（只看签名），这是给单测与
     * 尚未接入的服务留的兼容位。<b>四个业务服务的 {@code SecurityConfig} 都传了它</b>，
     * 见各服务的 {@code loginRequiredAuthFilter}。
     */
    private final UserStatusChecker userStatusChecker;

    public LoginRequiredAuthFilter(ObjectMapper objectMapper,
                                   List<Rule> protectedRules,
                                   List<Rule> whitelistRules) {
        this(objectMapper, protectedRules, whitelistRules, null);
    }

    public LoginRequiredAuthFilter(ObjectMapper objectMapper,
                                   List<Rule> protectedRules,
                                   List<Rule> whitelistRules,
                                   UserStatusChecker userStatusChecker) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.protectedRules = List.copyOf(Objects.requireNonNull(protectedRules, "protectedRules"));
        this.whitelistRules = List.copyOf(Objects.requireNonNull(whitelistRules, "whitelistRules"));
        this.userStatusChecker = userStatusChecker;
    }

    /** 便捷工厂：{@code rule("*", "/api/**")}。 */
    public static Rule rule(String method, String pattern) {
        return new Rule(method, pattern);
    }

    /**
     * 排在 {@link AdminOnlyAuthFilter}（10）之前。
     *
     * <p>顺序是有意义的：无 token 时本类先回 401（"请先登录"），
     * 而不是让管理员闸门回报同一个 401 却带着管理员的语义；
     * 有 token 但非管理员时本类放行、由管理员闸门回 403 —— 恰好是
     * T66 验收要的"401 与 403 并存"。
     */
    @Override
    public int getOrder() {
        return 5;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // CORS 预检不带凭证，必须放行（理由见类注释）
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        if (matchesAny(request, whitelistRules)) {
            return true;
        }
        return !matchesAny(request, protectedRules);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        Long userId = TokenAuth.userId(request.getHeader(JwtUtils.HEADER_NAME));
        if (userId == null) {
            log.warn("业务接口被未登录访问：{} {}（无有效 token，已按 401 拒绝）",
                    request.getMethod(), request.getRequestURI());
            writeUnauthorized(response);
            return;
        }
        // ── T222 ①：令牌没过期不等于这个人还能用 ────────────────────────────────
        // 改前：只验签名 → 管理端把账号禁用之后，**禁用前签发的令牌能用满 7 天**。
        // 这里补一次吊销检查（实现见 JdbcUserStatusChecker，直查 sys_user.status）。
        //
        // 为什么返回 401（而不是 403）：从调用方视角，这次"身份不再成立"，
        // 与令牌过期是同一类结果 —— 前端 request.js 见到 401 会清掉本地 token 并回登录页，
        // 正是"会话已失效"该有的动作（403 不清 token，用户会停在一个每个接口都失败的页面）。
        // body 里的 code 给 606（账号已被禁用），把"为什么失效"说清楚。
        if (userStatusChecker != null
                && userStatusChecker.check(userId) == UserStatusChecker.Status.DISABLED) {
            log.warn("已禁用账号的令牌被使用：{} {}（userId={}，已按 401 拒绝）",
                    request.getMethod(), request.getRequestURI(), userId);
            writeDisabled(response);
            return;
        }
        chain.doFilter(request, response);
    }

    /** 当前请求的「方法 + 路径」是否命中给定规则集合中的任意一条。 */
    private boolean matchesAny(HttpServletRequest request, List<Rule> rules) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return false;
        }
        String method = request.getMethod();
        for (Rule rule : rules) {
            boolean methodHit = rule.method() == null
                    || "*".equals(rule.method())
                    || rule.method().equalsIgnoreCase(method);
            if (methodHit && PATH_MATCHER.match(rule.pattern(), uri)) {
                return true;
            }
        }
        return false;
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.reset();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(),
                new Result<>(ResultCode.UNAUTHORIZED.getCode(),
                        ResultCode.UNAUTHORIZED.getMessage(), null));
    }

    /**
     * 禁用账号：HTTP 401 + 业务码 606。
     *
     * <p>文案与登录接口被拒时**逐字一致**（{@code ResultCode.USER_DISABLED}）：
     * 同一个事实（这个账号已被禁用）不该因为走哪条路径而说法不同。
     */
    private void writeDisabled(HttpServletResponse response) throws IOException {
        response.reset();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(),
                new Result<>(ResultCode.USER_DISABLED.getCode(),
                        ResultCode.USER_DISABLED.getMessage(), null));
    }
}

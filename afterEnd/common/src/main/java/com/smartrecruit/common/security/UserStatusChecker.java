package com.smartrecruit.common.security;

/**
 * 「这个 userId 现在还能不能用」的判定入口（T222 ①）。
 *
 * <p><b>为什么要有它</b>：JWT 是<b>无状态</b>的 —— 签发那一刻写进 token 的东西，
 * 之后谁也改不了。于是"管理端把账号禁用"这件事只能改数据库，而
 * {@code AdminOnlyAuthFilter} / {@code LoginRequiredAuthFilter} 只验签名，
 * <b>禁用之后老令牌照样能用到 7 天过期</b>。审查报告把这条列为高危，正是因为它
 * 让"禁用"这个动作失去了权限含义：账号还能用，只是下次登录进不来。
 *
 * <p><b>为什么是接口 + 一个 JDBC 实现，而不是直接写在过滤器里</b>：
 * 过滤器在 common 里被四个服务复用，而"状态从哪读"是<b>部署相关</b>的决定
 * （今天直查库，明天可能换 Redis / 用户服务的内部接口）。过滤器只依赖
 * {@link #check(Long)} 这一件事，换实现不用碰安全边界代码；单测里也能直接
 * 塞一个桩，不用起 Spring 上下文和数据库。
 *
 * <p><b>三态而不是 boolean</b>：必须能区分"查不到"和"确认可用"。
 * 把"查询失败"当成可用（fail-open）还是不可用（fail-closed）是一次
 * <b>可用性 vs 严格性</b>的取舍，得由调用方显式决定，不能让实现偷偷替它决定。
 */
public interface UserStatusChecker {

    /** 用户当前状态。 */
    enum Status {
        /** 正常可用。 */
        ACTIVE,
        /** 已被禁用/冻结（{@code sys_user.status = 0}）。 */
        DISABLED,
        /**
         * 无法判定：用户不存在、查不到数据源、查询抛异常。
         *
         * <p>调用方对 UNKNOWN 的处理方式见各过滤器里的注释 —— 当前统一<b>放行并 WARN</b>，
         * 理由写在 {@link JdbcUserStatusChecker} 类注释的"为什么失败放行"。
         */
        UNKNOWN
    }

    /** 判定一个已登录用户的当前状态。{@code userId} 为 null 时返回 {@link Status#UNKNOWN}。 */
    Status check(Long userId);
}

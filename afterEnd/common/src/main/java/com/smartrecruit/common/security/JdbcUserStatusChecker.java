package com.smartrecruit.common.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

/**
 * 直查 {@code sys_user.status} 的 {@link UserStatusChecker}（T222 ①）。
 *
 * <h3>这里做的三件事</h3>
 * <ol>
 *   <li>一次主键查询：{@code SELECT status FROM sys_user WHERE id = ?}；</li>
 *   <li>{@code status = 0} → {@link Status#DISABLED}，其余（含 null）→ {@link Status#ACTIVE}；</li>
 *   <li>查不到（用户被删）/ 没有数据源 / 查询异常 → {@link Status#UNKNOWN}，<b>由调用方决定</b>。</li>
 * </ol>
 *
 * <h3>为什么用 JDBC 直连，而不是各服务各写一个 Mapper / Feign 调用户服务</h3>
 * <ul>
 *   <li><b>能不能用 MyBatis Mapper</b>：不能。common 里的 {@code @Mapper} 只有在
 *       {@code AdminAuditConfig}（{@code @ConditionalOnClass(Aspect)}）扫包时才会注册，
 *       那只覆盖 admin/job/match；user/resume 的 Mapper 靠"启动类包名自动扫描"，
 *       <b>扫不到 common 包</b>。而给那两个服务再加一个 {@code @MapperScan} 会关掉自动扫描兜底，
 *       把它们自己的 Mapper 一起弄丢 —— 这是 T220 已经踩过的坑。</li>
 *   <li><b>能不能 Feign 调用户服务</b>：过滤器里发 HTTP 会在鉴权链路上再套一层鉴权
 *       （被调方也要 token、也要判定），环路风险与故障放大都不划算；而且每个请求多一跳。</li>
 *   <li><b>所以</b>：五个服务连的是<b>同一个库</b>（{@code smart_resume}），主键查一列是
 *       最便宜、最不依赖拓扑的做法，也不需要任何新的 Mapper 注册。</li>
 * </ul>
 *
 * <h3>为什么不用"JWT 里加会话版本戳"（工单给的另一条路，二选一的取舍在这里）</h3>
 * 版本戳的做法是给 {@code sys_user} 加一列 {@code session_version}，签发时写进 token、
 * 校验时比对。问题在于<b>比对的两边必须在同一处拿到"当前版本"</b>：
 * <ul>
 *   <li>每次请求去库/缓存里读当前版本 —— 那和本实现是同一笔开销，只是多了一个字段；</li>
 *   <li>把版本号放在 token 里自校验 —— 做不到，token 里的东西本来就改不了，
 *       这正是要解决的问题。</li>
 * </ul>
 * 还有一条现实代价：<b>存量令牌里没有版本字段</b>。加了这个校验就必须回答
 * "缺字段的旧令牌算不算通过"—— 判不通过等于上线瞬间把所有人（含管理员）踢下线，
 * 判通过等于新机制对老令牌完全无效。本实现<b>不动 token 结构</b>：
 * 老令牌继续有效，只是每次多问一句"这个 id 现在还能不能用"，因此"解封即能登、
 * 禁用即失效"对<b>存量会话和存量令牌</b>同时成立。
 *
 * <h3>为什么<b>不做缓存</b>（这是本单最重要的取舍，答辩会被追问）</h3>
 * 现成的两条路都能省掉这条查询，但都会让"禁用"变成<b>迟滞生效</b>：
 * <ul>
 *   <li><b>Redis 缓存 60s</b>：五个服务共享一份键，禁用时删除键就能做到全局即时 ——
 *       但<b>"能不能登录"不该依赖 Redis 的可用性</b>。compose 里现在确实有 redis 服务
 *       （T215 的 requestId 幂等回执、T219 的列表 count 缓存要用），可那些是<b>旁路缓存</b>：
 *       挂了只影响幂等与计数，业务还能跑。把它放进鉴权链路，挂了就是全站登不进、
 *       禁掉的账号又能进 —— 用一个非核心组件的可用性去换一个安全判定的可用性，不划算。
 *       另外，换成 Redis 也躲不开"谁负责删键"：禁用发生在 admin-service，
 *       另外四个服务读的是同一个键，仍要维护一套主动失效协议。</li>
 *   <li><b>进程内缓存 60s</b>：删不掉别的进程里的那份 —— 管理端在 admin-service 里禁用，
 *       job/match 那边的缓存还得等 TTL 走完，最长 60 秒内老令牌照样能用。</li>
 * </ul>
 * 本单选择的顺序是<b>实时性优先</b>：每个已登录请求多一次主键查询（{@code sys_user}
 * 是本项目最小的表之一，55 行量级），换来"禁用即失效、解封即能登"的 0 秒延迟。
 * <b>代价如实写在这里</b>：已登录请求的 DB 往返 +1。若将来 QPS 上来，正确的改法是
 * 加一层带主动失效的共享缓存（Redis），而不是把它退回进程内缓存。
 *
 * <h3>为什么查询失败选择"放行"（fail-open）</h3>
 * 这条查询是<b>附加的吊销检查</b>，不是身份校验本身：签名仍然验过、userId 仍然解析出来了。
 * 如果把它做成 fail-closed，"用户服务/数据库抖一下 → 全站所有人被踢下线"，
 * 故障面比"禁用晚几秒生效"大得多。所以这里失败只记 ERROR 日志并返回 UNKNOWN，
 * 由过滤器放行 —— <b>但日志里必须留下痕迹</b>，否则就是静默失效。
 */
@Slf4j
@Component
public class JdbcUserStatusChecker implements UserStatusChecker {

    /** 主键查一列，命中唯一索引，代价固定。 */
    static final String SQL = "SELECT status FROM sys_user WHERE id = ?";

    private final ObjectProvider<DataSource> dataSourceProvider;

    /** 惰性解析一次即可（DataSource 是单例）；volatile 发布，读侧无需加锁。 */
    private volatile DataSource dataSource;

    /** "没有数据源"只该吵一次，否则每个请求刷一条 WARN 会把日志淹掉。 */
    private volatile boolean missingDataSourceWarned = false;

    public JdbcUserStatusChecker(ObjectProvider<DataSource> dataSourceProvider) {
        this.dataSourceProvider = dataSourceProvider;
    }

    @Override
    public Status check(Long userId) {
        if (userId == null) {
            return Status.UNKNOWN;
        }
        DataSource ds = resolveDataSource();
        if (ds == null) {
            if (!missingDataSourceWarned) {
                missingDataSourceWarned = true;
                log.warn("T222 用户状态检查不可用：本进程没有 DataSource，禁用账号的老令牌将不被拦截"
                        + "（登录侧仍会拒绝禁用账号）。只提示一次。");
            }
            return Status.UNKNOWN;
        }
        try (Connection connection = ds.getConnection();
             PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setLong(1, userId);
            // 3 秒上限：这条查询挂在鉴权链路上，一旦它卡住，**所有**已登录请求都会跟着卡。
            // 主键查询正常在毫秒级；超时即走下面的 fail-open 分支，不让一次慢查询拖垮全站。
            statement.setQueryTimeout(3);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    // 用户已被删除：本单只回答"是否禁用"，删号后各端点原有的业务校验照旧生效。
                    // 不把它升级成 401，是为了把改动面严格限制在"禁用"这一条上。
                    log.debug("T222 状态检查：userId={} 不存在，按 UNKNOWN 放行（删号由业务层处理）", userId);
                    return Status.UNKNOWN;
                }
                int status = rs.getInt(1);
                boolean nullStatus = rs.wasNull();
                return mapStatus(status, nullStatus);
            }
        } catch (Exception e) {
            // fail-open，但必须留痕（理由见类注释最后一节）。
            log.error("T222 用户状态检查失败（按 UNKNOWN 放行，禁用可能延迟生效）：userId={}", userId, e);
            return Status.UNKNOWN;
        }
    }

    /**
     * 「一行 status → 三态」的唯一映射（单独抽出来是为了能脱离数据库做单测）。
     *
     * <p>口径：{@code 0} = 禁用/冻结；{@code 1}（以及任何非 0 的历史脏值、
     * 以及列为 null 的情况）= 正常。
     * <b>null 不按禁用处理</b>：脏数据把账号平白锁死，比"少拦一个"更难向用户解释，
     * 而 {@code sys_user.status} 是 {@code NOT NULL DEFAULT 1}，正常路径根本不会出现 null。
     */
    static Status mapStatus(int status, boolean nullStatus) {
        if (!nullStatus && status == 0) {
            return Status.DISABLED;
        }
        return Status.ACTIVE;
    }

    private DataSource resolveDataSource() {
        DataSource current = dataSource;
        if (current == null) {
            current = dataSourceProvider.getIfAvailable();
            dataSource = current;
        }
        return current;
    }
}

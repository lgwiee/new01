package com.smartrecruit.job.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 存量 JD 批量回填结果（T112/B，T113 扩展计数口径）。
 *
 * <p><b>恒等式</b>：{@code requested == updated + skipped + notFound + failed + offline}
 * —— 五个出口互斥，一条岗位只会落进其中一个。这条恒等式是给复验用的：
 * 对不上就说明有分支漏算了。
 *
 * <p>（T123 起多了 {@code offline}：判成"平台已过期"并真的落库下架的那一批。
 * 它与 {@code notFound} 的区别不是文案，而是<b>有没有动库</b> ——
 * 所以不能合并成一个数字，否则"未找到 3 条"里到底有几条被下架了永远说不清。）
 *
 * <h3>T113 为什么把 {@code notFound} 从 {@code failed} 里拆出来</h3>
 * 原来的 {@code failed} 混装了三件性质完全不同的事：
 * <ol>
 *   <li><b>该岗位已经从平台下架</b>（重搜两页都没有）—— 这不是故障，
 *       是"这条数据本来就补不到了"，重跑一百次也一样；</li>
 *   <li><b>采集端报错 / 被风控</b> —— 这才是需要人介入的故障；</li>
 *   <li><b>取到了但正文不合格</b>（&lt; 80 字符）—— 数据问题，不是故障。</li>
 * </ol>
 * 混在一起的后果很实际：5 条里 3 条下架时显示"失败 3"，管理员会去查采集端日志，
 * 而日志里什么都没有 —— 因为压根没出错。分开计之后，"失败"这个数字重新变成
 * <b>值得报警的信号</b>。
 */
@Data
public class JdBackfillResponse {

    /** 本次选中的岗位条数（已有 JD 的也算进来，它们会落到 skipped）。 */
    private Integer requested;

    /** 真正写进 jd_text 的条数。 */
    private Integer updated;

    /** 跳过的条数。<b>唯一原因是"已有 JD"</b> —— 幂等：不覆盖、不重复写。 */
    private Integer skipped;

    /**
     * 重搜未命中的条数（T113）。
     *
     * <p>含义很具体：按标题、按公司名各搜 1 页（15 条）都没有这条岗位的 URL。
     * <b>不算失败</b> —— 绝大多数情况是该岗位已从平台下架，属于数据自然损耗。
     * 前端/报告里应显示成「未找到（可能已下架）」，不要标红。
     */
    private Integer notFound;

    /** 真正的失败条数（采集端报错、风控、详情没取到正文）。 */
    private Integer failed;

    /**
     * 本次<b>真的落了库</b>的下架条数（T123）。
     *
     * <p>口径很硬：只有"采集端给 NOT_FOUND + {@code http_status=404}"、
     * 且通过了"连续 2 条"与"每 5 条对照探测"两道闸的岗位才算 ——
     * 这些行在库里是 {@code status=0, offline_reason='job_expired'}。
     *
     * <p>为什么必须与 {@link #getNotFound()} 分开：
     * <ul>
     *   <li>{@code notFound} 是"这一次没取到，原因未知"（重搜未命中 / 证据不足的 NOT_FOUND）；</li>
     *   <li>{@code offline} 是"这一次确定了它已经没了，并且已经写进库"。</li>
     * </ul>
     * 合成一个数字的话，管理员没法判断"这批是不是撞上了一堆死号"，
     * 也就没法判断下一批还该不该继续补。
     */
    private Integer markedOffline;

    /**
     * 本次的详情获取方式（T113 可观测字段）。
     *
     * <ul>
     *   <li>{@code per_id} —— 采集端支持 {@code /api/jobs/detail}，只为目标岗位打详情；</li>
     *   <li>{@code batch_prefix} —— 采集端不支持，只能按"前 N 条"取（会为夹在中间的
     *       无关岗位也打详情，慢）；</li>
     *   <li>{@code direct_platform_id} —— <b>T120</b>：库里就有平台岗位 ID（猎聘），
     *       一条搜索都不发，直接按 ID 取详情；</li>
     *   <li>{@code none} —— 本批没有需要详情的岗位（全是 skipped / 非 BOSS 来源）。</li>
     * </ul>
     *
     * <p>把它放进响应而不是只写日志：验收时"为什么这批跑了 70s 而那批跑了 300s"
     * 一眼就能看出来是哪条路径，不用去翻日志猜。
     */
    private String detailMode;

    /** 实际发起的<b>定位搜索</b>次数（T113：目标是"每批 ≤2 次"）。 */
    private Integer searchCalls;

    /** 实际发起的<b>详情请求</b>条数（per_id 逐条 / batch_prefix 按前缀批量）。 */
    private Integer detailCalls;

    /** 实际用过的搜索关键词，按发起顺序。用于核对"每批最多 2 次"是否成立。 */
    private List<String> searchedQueries = new ArrayList<>();

    /** 整个批次耗时（毫秒）。 */
    private Long elapsedMs;

    /**
     * 备注。目前只在两种情况填：
     * 批次被<b>风控</b>中断（{@code aborted}），或任务排队等待。
     *
     * <p>为什么中断也要回 200 而不是抛错：已经补上的那几条是<b>有效数据</b>，
     * 调用方需要拿到"补了几条、停在哪"，而不是一个 500。
     */
    private String note;

    /** 逐条明细，顺序与处理顺序一致（串行，所以就是取数顺序）。 */
    private List<Detail> details = new ArrayList<>();

    /**
     * 单条处理结果。
     *
     * <p>{@code jdLen} 是<b>落库后</b>该行 jd_text 的字符数：
     * 成功时是新写入的长度，跳过时是库中已有长度，其余为 0。
     */
    @Data
    @NoArgsConstructor
    public static class Detail {

        /** {@link #getResult()} 的取值：真的写进去了。 */
        public static final String RESULT_UPDATED = "updated";
        /** 已有合格 JD / 处理期间被别人补过 —— 幂等跳过。 */
        public static final String RESULT_SKIPPED = "skipped";
        /** 重搜未命中：岗位很可能已下架。<b>不是故障。</b> */
        public static final String RESULT_NOT_FOUND = "notFound";
        /** 采集端报错、风控、正文不合格。 */
        public static final String RESULT_FAILED = "failed";

        /**
         * 已判为"平台已过期"并<b>落库下架</b>（T123）。
         *
         * <p>与 {@link #RESULT_NOT_FOUND} 的差别只有一条，但很关键：
         * 这个结果意味着<b>库里那一行已经是 {@code status=0} 了</b>。
         * 前端/报告里应显示成「已下架（过期）」，并且不能再提示"下次再试"——
         * 重试一百次也不会变回在招。
         */
        public static final String RESULT_OFFLINE = "offline";

        /** job.id */
        private Long id;

        /** true = 本次写入了 JD（与 {@code result == "updated"} 同义，保留给老前端）。 */
        private Boolean ok;

        /**
         * 落库后的四态（T113）。
         *
         * <p>为什么在 {@code ok} 之外再加一个字段：{@code ok} 只能表达两态，
         * 而"跳过"和"未找到"在 UI 上必须分开（一个是正常运行、一个是数据损耗）。
         * 靠 error 字符串猜类型太脆 —— 改一个字前端就判错。
         */
        private String result;

        /** 落库后 jd_text 的字符数。 */
        private Integer jdLen;

        /** 失败/跳过原因；成功时为 null。 */
        private String error;

        /**
         * 这一条走的是哪条详情路径（T114）。
         *
         * <p>取值与批次级的 {@link JdBackfillResponse#getDetailMode()} 同一套：
         * {@code per_id} / {@code batch_prefix} / {@code direct_platform_id} / {@code none}。
         *
         * <p>为什么批次级有了还要每条一份：批次级只说"这批用了什么方式"，
         * 而一批里通常<b>前几条是 skipped、中间是 per_id</b> —— 把 batch_prefix
         * 贴到一条压根没取详情的 skipped 行上是错的。逐条记账才能在明细里
         * 解释"这行为什么花了 22 秒、那行为什么 0 毫秒"。
         */
        private String detailMode;

        /**
         * 这一条从<b>上一条处理完</b>到本条处理完的墙钟毫秒数（T114）。
         *
         * <p>口径说明（很重要，别按字面理解成"本条请求耗时"）：
         * 它<b>包含</b>该条之前的节流等待（详情 15~25 秒的 pause），因为那正是
         * 管理员想知道的那部分时间 —— 一批跑 300 秒，慢在节流还是慢在请求，
         * 看这个数分布就清楚了。
         *
         * <p>因此第一条约等于"从批次开始到第一条完成"（通常是 0，因为
         * 第一道闸的 skipped 是纯内存判断）；搜索阶段的 notFound 是成批追加的，
         * 它们各自分到的间隔很小 —— 这是同一个口径的自然结果，不是 bug。
         */
        private Long elapsedMs;

        public static Detail updated(Long id, int jdLen) {
            return of(id, true, RESULT_UPDATED, jdLen, null);
        }

        public static Detail skipped(Long id, int jdLen, String reason) {
            return of(id, false, RESULT_SKIPPED, jdLen, reason);
        }

        public static Detail notFound(Long id, String reason) {
            return of(id, false, RESULT_NOT_FOUND, 0, reason);
        }

        public static Detail failed(Long id, String error) {
            return of(id, false, RESULT_FAILED, 0, error);
        }

        /**
         * T123：本条已被标记下架（{@code status=0 + offline_reason='job_expired'}）。
         *
         * <p>{@code ok=false} 是刻意的：它没有补到 JD。别因为"成功处理了"就置 true ——
         * {@code ok} 的历史语义是"这条岗位的 JD 有没有变长"，老前端拿它算成功率。
         */
        public static Detail offline(Long id, String reason) {
            return of(id, false, RESULT_OFFLINE, 0, reason);
        }

        static Detail of(Long id, boolean ok, String result, Integer jdLen, String error) {
            Detail d = new Detail();
            d.setId(id);
            d.setOk(ok);
            d.setResult(result);
            d.setJdLen(jdLen == null ? 0 : jdLen);
            d.setError(error);
            return d;
        }
    }
}

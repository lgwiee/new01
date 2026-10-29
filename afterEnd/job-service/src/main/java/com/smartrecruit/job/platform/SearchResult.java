package com.smartrecruit.job.platform;

import java.util.ArrayList;
import java.util.List;

/**
 * 「搜一轮」的返回：列表 + <b>分页元信息</b>（T151）。
 *
 * <h3>为什么要带 pagesFetched / hasMore</h3>
 * T148-P1① 的"不足一页即终止"守卫需要三个只有分页循环内部才知道的事实：
 * 到底发了几页、最后一页平台说没说 "还有更多"、因为哪一条停了。
 * 改造前这三样在 {@code BossApiClient#searchWithPageGuard} 里算完就丢了，
 * 只返回 {@code List<BossJobItem>} —— 于是上层（比如以后要做"这次采集为什么只拿到 8 条"
 * 的排障，或者额度结算要用实际页数）只能靠数日志行。
 *
 * <p>现在它们是<b>返回值的一部分</b>，谁调 search 谁就拿到了。
 */
public class SearchResult {

    /** 停止原因：让"为什么只有这么多"能从结果里直接读出来，而不是去翻日志。 */
    public enum StopReason {
        /** 本页条数少于平台每页固定条数 —— 已经到底（核心守卫）。 */
        SHORT_PAGE,
        /** 本页返回空 —— 天然终止信号。 */
        EMPTY_PAGE,
        /** 采集端明确 {@code pagination.has_more=false}。 */
        NO_MORE,
        /** 已攒够调用方要的条数，不必再翻。 */
        COUNT_REACHED,
        /** 页数上限用完了（不是到底，是没额度/没要求再翻）。 */
        PAGE_LIMIT,
        /**
         * T158：采集端的详情安全阀触发了（风控码 / 掉登录 / 连续 2 条失败）。
         *
         * <p>它比其余几种都<b>更该停</b>：平台已经在限流或掉登录，继续翻页不是"多拿几条"，
         * 而是把临时封禁拖成长期封禁。所以守卫看到它就立刻终止，不再发下一页请求。
         */
        DETAIL_ABORTED,
        /** 采集端回 ok=false 或空信封 —— 这一页就没拿到。 */
        COLLECTOR_ERROR
    }

    /**
     * 采集端对「详情补 JD」的自述（T158）。
     *
     * <h3>为什么它要跟着 SearchResult 走</h3>
     * T157 已经把 {@code pagination.detail} 解析进 DTO，但<b>没有任何人读</b> ——
     * 于是"这一批 detail 试了几条、成几条、是否被安全阀掐断"依然只有采集端自己知道。
     * 放进 {@code SearchResult} 之后，调 search 的那一层（入库编排、任务统计）拿到的
     * 就不只是 {@code List}，而是"数据 + 这批数据是怎么来的"。
     *
     * <p>未开启（或老版本采集端不回该键）时恒为 {@link #EMPTY}，{@code attempted=0}，
     * 所有既有判断分支的取值与改造前逐字一致。
     */
    public static class DetailMeta {

        /** 什么都没发生：没开带 JD、或采集端没返回 {@code pagination.detail}。 */
        public static final DetailMeta EMPTY = new DetailMeta(false, 0, 0, 0, null, null);

        private final boolean enabled;
        private final int attempted;
        private final int ok;
        private final int failed;
        private final String aborted;
        private final String firstJdError;

        public DetailMeta(boolean enabled, int attempted, int ok, int failed, String aborted,
                          String firstJdError) {
            this.enabled = enabled;
            this.attempted = Math.max(0, attempted);
            this.ok = Math.max(0, ok);
            this.failed = Math.max(0, failed);
            this.aborted = (aborted == null || aborted.isBlank()) ? null : aborted.trim();
            this.firstJdError = (firstJdError == null || firstJdError.isBlank())
                    ? null : firstJdError.trim();
        }

        /** 把采集端那个 DTO 转成本类型；{@code null} 入参返回 {@link #EMPTY}。 */
        public static DetailMeta of(com.smartrecruit.job.dto.BossSearchResponse.Detail d) {
            return of(d, null);
        }

        /**
         * @param firstJdError 本页第一条"带 {@code jd_error} 却没拿到正文"的岗位错误码（可为 null）。
         *                     <b>不在 {@code pagination.detail} 里</b>——那是每条 item 上的字段
         *                     （T157 加的），由调用方从 {@code data} 里挑第一条。
         */
        public static DetailMeta of(com.smartrecruit.job.dto.BossSearchResponse.Detail d, String firstJdError) {
            if (d == null && firstJdError == null) {
                return EMPTY;
            }
            if (d == null) {
                return new DetailMeta(true, 0, 0, 0, null, firstJdError);
            }
            return new DetailMeta(
                    Boolean.TRUE.equals(d.getEnabled()),
                    d.getAttempted() == null ? 0 : d.getAttempted(),
                    d.getOk() == null ? 0 : d.getOk(),
                    d.getFailed() == null ? 0 : d.getFailed(),
                    d.getAborted(),
                    firstJdError);
        }

        /**
         * 多页累加：条数相加，{@code aborted} / {@code firstJdError} 都保留<b>第一个</b>非空的。
         *
         * <p>为什么留第一个而不是最后一个：安全阀一旦触发，后面就不该再有请求；
         * 真出现了第二个，那是"该停没停"的 bug，报第一个才是根因。
         */
        public DetailMeta plus(DetailMeta other) {
            if (other == null) {
                return this;
            }
            return new DetailMeta(
                    this.enabled || other.enabled,
                    this.attempted + other.attempted,
                    this.ok + other.ok,
                    this.failed + other.failed,
                    this.aborted != null ? this.aborted : other.aborted,
                    this.firstJdError != null ? this.firstJdError : other.firstJdError);
        }

        public boolean isEnabled() {
            return enabled;
        }

        public int getAttempted() {
            return attempted;
        }

        public int getOk() {
            return ok;
        }

        public int getFailed() {
            return failed;
        }

        /** 安全阀原文；未触发为 {@code null}。 */
        public String getAborted() {
            return aborted;
        }

        /**
         * 首个"没拿到正文"的岗位错误码（采集端写在 item 的 {@code jd_error} 上）；没有失败为 {@code null}。
         *
         * <p>与 {@link #getAborted()} 的分工：{@code aborted} 是"整批被掐断"的结论级原因，
         * 这个是"单条为什么没取到"的症状。两者都可能为 null（没开 / 全成功）。
         */
        public String getFirstJdError() {
            return firstJdError;
        }

        @Override
        public String toString() {
            return "detail{enabled=" + enabled + ", attempted=" + attempted
                    + ", ok=" + ok + ", failed=" + failed
                    + ", aborted=" + aborted + ", firstJdError=" + firstJdError + '}';
        }
    }

    private final String platform;
    private final List<PlatformJobItem> items;
    private final int pagesFetched;
    private final boolean hasMore;
    private final StopReason stopReason;
    private final DetailMeta detail;

    public SearchResult(String platform, List<PlatformJobItem> items,
                        int pagesFetched, boolean hasMore, StopReason stopReason) {
        this(platform, items, pagesFetched, hasMore, stopReason, DetailMeta.EMPTY);
    }

    public SearchResult(String platform, List<PlatformJobItem> items,
                        int pagesFetched, boolean hasMore, StopReason stopReason, DetailMeta detail) {
        this.platform = platform;
        this.items = items == null ? new ArrayList<>() : items;
        this.pagesFetched = pagesFetched;
        this.hasMore = hasMore;
        this.stopReason = stopReason;
        this.detail = detail == null ? DetailMeta.EMPTY : detail;
    }

    public String getPlatform() {
        return platform;
    }

    public List<PlatformJobItem> getItems() {
        return items;
    }

    /** 实际发出的搜索请求页数（用于额度结算与"到底翻了几页"的核对）。 */
    public int getPagesFetched() {
        return pagesFetched;
    }

    /**
     * 停止时是否<b>仍可能有更多</b>数据。
     *
     * <p>只有 {@link StopReason#COUNT_REACHED} / {@link StopReason#PAGE_LIMIT}
     * 会是 true —— 前者是"我们要够了"，后者是"没让我们翻"。其余三种都是"平台说到此为止"。
     */
    public boolean isHasMore() {
        return hasMore;
    }

    public StopReason getStopReason() {
        return stopReason;
    }

    /** 这批数据是怎么补的 JD（T158）；没开带 JD 时是 {@link DetailMeta#EMPTY}。 */
    public DetailMeta getDetail() {
        return detail;
    }

    public int size() {
        return items.size();
    }

    @Override
    public String toString() {
        return "SearchResult{platform=" + platform + ", items=" + items.size()
                + ", pagesFetched=" + pagesFetched + ", hasMore=" + hasMore
                + ", stopReason=" + stopReason + ", " + detail + '}';
    }
}

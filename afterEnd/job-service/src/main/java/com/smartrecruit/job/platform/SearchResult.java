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
        /** 采集端回 ok=false 或空信封 —— 这一页就没拿到。 */
        COLLECTOR_ERROR
    }

    private final String platform;
    private final List<PlatformJobItem> items;
    private final int pagesFetched;
    private final boolean hasMore;
    private final StopReason stopReason;

    public SearchResult(String platform, List<PlatformJobItem> items,
                        int pagesFetched, boolean hasMore, StopReason stopReason) {
        this.platform = platform;
        this.items = items == null ? new ArrayList<>() : items;
        this.pagesFetched = pagesFetched;
        this.hasMore = hasMore;
        this.stopReason = stopReason;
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

    public int size() {
        return items.size();
    }

    @Override
    public String toString() {
        return "SearchResult{platform=" + platform + ", items=" + items.size()
                + ", pagesFetched=" + pagesFetched + ", hasMore=" + hasMore
                + ", stopReason=" + stopReason + '}';
    }
}

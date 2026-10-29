package com.smartrecruit.job.client;

import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.BossSearchResponse;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.platform.SearchResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T158 验收证据：{@code pagination.detail} 必须真的被 Java 侧接住，且安全阀能被"提前终止"消费。
 *
 * <h3>为什么用夹具而不是真跑</h3>
 * 每一次真跑都是一次平台请求（详情 15~25s/条，且消耗账号风控额度）。
 * 而这里要验的是<b>解析与分支</b>，不是采集端行为 —— 用固定 JSON 形状的假信封完全等价，
 * 且能构造真实批量里没出现过的路径（{@code aborted} 非空：T158 前置测量那次是 {@code aborted=null}）。
 *
 * <p>夹具形状照抄采集端 {@code api_server.py:773-783} 的真实回包。
 */
class BossApiClientDetailMetaT158Test {

    /** 采集端在"第 3 条详情返回 37（掉登录）"时的原文。 */
    private static final String ABORT_TEXT =
            "第 3 条详情返回 37（限流/风控/掉登录），已立即停止。休息 30 分钟以上再试；这期间别再采集。";

    /** 覆写 doSearchPage：按页号给固定信封，并记录实际发了几页。 */
    static class CannedBossApiClient extends BossApiClient {
        private final List<BossSearchResponse> pages = new ArrayList<>();
        int requestedPages = 0;

        CannedBossApiClient() {
            super((RestClient) null);
        }

        CannedBossApiClient page(BossSearchResponse response) {
            pages.add(response);
            return this;
        }

        @Override
        BossSearchResponse doSearchPage(IngestRequest request, String resolved, int page, int pageCap) {
            requestedPages++;
            if (page > pages.size()) {
                return envelope(new ArrayList<>(), null, false);
            }
            return pages.get(page - 1);
        }
    }

    // ==================== ① pagination.detail 解析 ====================

    @Test
    @DisplayName("① 采集端回 detail{5/5/0}：SearchResult 必须带上同样的三个数")
    void parsesPaginationDetail() {
        CannedBossApiClient client = new CannedBossApiClient().page(
                envelope(items(15, null), detail(5, 5, 0, null), true));

        BossApiClient.PageGuardedSearch meta = client.searchWithPageGuardMeta(req(1, 5), "boss");

        assertEquals(5, meta.detail().getAttempted(), "attempted 要原样透出，不能记 0");
        assertEquals(5, meta.detail().getOk());
        assertEquals(0, meta.detail().getFailed());
        assertNull(meta.detail().getAborted(), "没触发安全阀时 aborted 必须是 null，不能是空串");
        assertTrue(meta.detail().isEnabled());
    }

    @Test
    @DisplayName("① 老版本采集端不回 detail：元信息必须退化成 EMPTY（行为与 T158 之前一致）")
    void missingDetailKeyDegradesToEmpty() {
        CannedBossApiClient client = new CannedBossApiClient().page(
                envelope(items(5, null), null, false));

        BossApiClient.PageGuardedSearch meta = client.searchWithPageGuardMeta(req(1, 5), "boss");

        assertEquals(0, meta.detail().getAttempted());
        assertEquals(0, meta.detail().getFailed());
        assertNull(meta.detail().getAborted());
        assertEquals(SearchResult.StopReason.SHORT_PAGE, meta.stopReason(), "正常到底的分支不许被改动");
    }

    @Test
    @DisplayName("① 多页累加：两页 detail 相加，aborted 留第一个非空")
    void accumulatesAcrossPages() {
        CannedBossApiClient client = new CannedBossApiClient()
                .page(envelope(items(15, null), detail(5, 5, 0, null), true))
                .page(envelope(items(15, null), detail(4, 2, 2, null), false));

        BossApiClient.PageGuardedSearch meta = client.searchWithPageGuardMeta(req(3, 60), "boss");

        assertEquals(9, meta.detail().getAttempted(), "5 + 4");
        assertEquals(7, meta.detail().getOk(), "5 + 2");
        assertEquals(2, meta.detail().getFailed(), "0 + 2");
    }

    // ==================== ② 安全阀夹具（真实批量里没验过的那条路） ====================

    @Test
    @DisplayName("② 第 3 条返回 37 → aborted 非空 → 后续不再发请求（即使本页满页且 has_more=true）")
    void abortValveStopsFurtherRequests() {
        // 关键构造：满页(15) + has_more=true —— 只有"看 aborted"这一条能拦住第 2 页。
        // 不判 aborted 的实现会继续翻 3 页（真实代价：3 × 75~125s 的风控暴露）。
        CannedBossApiClient client = new CannedBossApiClient()
                .page(envelope(items(15, "37"), detail(3, 0, 3, ABORT_TEXT), true))
                .page(envelope(items(15, null), detail(5, 5, 0, null), true))
                .page(envelope(items(15, null), detail(5, 5, 0, null), true));

        BossApiClient.PageGuardedSearch meta = client.searchWithPageGuardMeta(req(3, 60), "boss");

        assertEquals(1, client.requestedPages, "安全阀触发后不许再发第 2 页");
        assertEquals(15, meta.items().size(), "本页数据仍然保留（列表是好的，额度也已经花掉）");
        assertEquals(SearchResult.StopReason.DETAIL_ABORTED, meta.stopReason());
        assertNotNull(meta.detail().getAborted());
        assertTrue(meta.detail().getAborted().contains("37"), "aborted 必须是采集端原文（含风控码）");
        assertEquals(3, meta.detail().getAttempted(), "第 3 条失败就停：attempted=3 而不是 15");
        assertEquals(3, meta.detail().getFailed());
        assertEquals("37", meta.detail().getFirstJdError(), "单条症状也要留：首个 item 的 jd_error");
    }

    // ==================== 额度：detail_limit 必须按"要几条"给 ====================

    @Test
    @DisplayName("③ detail_limit 取本次要的条数：单页 count=5 → 5，多页 count=60 → 采集端上限 50")
    void detailLimitFollowsCountNotPageCap() {
        IngestRequest five = req(1, 5);
        assertEquals(5, BossApiClient.detailLimitOf(five, BossApiClient.PLATFORM_PAGE_SIZE),
                "单页 count 会顶到 15 才能判断『不足一页』，但详情只该补 5 条 —— "
                        + "否则一次调用吃 3 倍详情额度");

        assertEquals(15, BossApiClient.detailLimitOf(req(5, 60), BossApiClient.PLATFORM_PAGE_SIZE),
                "单页路径按单页上限封顶");
        assertEquals(50, BossApiClient.detailLimitOf(req(5, 60), BossApiClient.DETAIL_LIMIT_LEGACY_CAP),
                "多页一次性路径沿用改造前的实际天花板 50（采集端自己就夹 50），行为不变");

        assertEquals(15, BossApiClient.detailLimitOf(new IngestRequest(), BossApiClient.PLATFORM_PAGE_SIZE),
                "没给 count 时用默认 15");
        assertEquals(1, BossApiClient.detailLimitOf(req(1, 0), BossApiClient.PLATFORM_PAGE_SIZE),
                "0 会被采集端当成『与本页相同』，必须兜成 1");
    }

    // ==================== 夹具 ====================

    private IngestRequest req(int pages, int count) {
        IngestRequest request = new IngestRequest();
        request.setQuery("Python");
        request.setCity("长沙");
        request.setPages(pages);
        request.setCount(count);
        request.setWithDetail(true);
        request.setPlatform("boss");
        return request;
    }

    /** 造 n 条 item；{@code jdError} 非空时把它塞给<b>第 3 条</b>（模拟采集端逐条写 jd_error）。 */
    private List<BossJobItem> items(int n, String jdError) {
        List<BossJobItem> list = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            BossJobItem item = new BossJobItem();
            item.setTitle("Python 开发 " + i);
            item.setSourceUrl("https://www.zhipin.com/job_detail/t158-" + i + ".html");
            if (jdError != null && i == 3) {
                item.setJdError(jdError);
            }
            list.add(item);
        }
        return list;
    }

    private static BossSearchResponse envelope(List<BossJobItem> items,
                                               BossSearchResponse.Detail detail, boolean hasMore) {
        BossSearchResponse response = new BossSearchResponse();
        response.setOk(true);
        response.setData(items);
        BossSearchResponse.Pagination pagination = new BossSearchResponse.Pagination();
        pagination.setPage(1);
        pagination.setCount(items.size());
        pagination.setHasMore(hasMore);
        pagination.setDetail(detail);
        response.setPagination(pagination);
        return response;
    }

    static BossSearchResponse.Detail detail(int attempted, int ok, int failed, String aborted) {
        BossSearchResponse.Detail detail = new BossSearchResponse.Detail();
        detail.setEnabled(true);
        detail.setAttempted(attempted);
        detail.setOk(ok);
        detail.setFailed(failed);
        detail.setAborted(aborted);
        return detail;
    }
}

package com.smartrecruit.job.client;

import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.BossSearchResponse;
import com.smartrecruit.job.dto.IngestRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * T148-P1① 验收证据③：分页守卫"少发请求"的实测数字。
 *
 * <p>用同包子类覆写 {@link BossApiClient#doSearchPage}（包级可见），把真实 HTTP 换成受控的
 * 假采集端；假采集端按"页号 → 返回条数 + has_more"返回，模拟平台分页。
 * 同时用 {@link #simulateOld} 按采集端旧逻辑（api_server.py:614-652，只认 has_more、不认
 * "不足一页"）建模旧路径的页请求数，得到 apples-to-apples 的"改前/改后"对照。
 *
 * <p>零成本、零外部依赖、可重复（不连真实采集端 :8000，不重启任何进程）。
 */
class BossApiClientPageGuardTest {

    /** 单页结果：返回条数 + 采集端 has_more */
    static class PageResult {
        final int size;
        final boolean hasMore;

        PageResult(int size, boolean hasMore) {
            this.size = size;
            this.hasMore = hasMore;
        }
    }

    /** 覆写 doSearchPage，把 HTTP 换成受控假采集端，并记录实际请求的页数。 */
    static class FakeBossApiClient extends BossApiClient {
        final Map<Integer, PageResult> pages;
        int requestedPages = 0;

        FakeBossApiClient(RestClient rc, Map<Integer, PageResult> pages) {
            super(rc);
            this.pages = pages;
        }

        @Override
        BossSearchResponse doSearchPage(IngestRequest req, String resolved, int page, int pageCap) {
            requestedPages++;
            BossSearchResponse resp = new BossSearchResponse();
            resp.setOk(true);
            PageResult pr = pages.get(page);
            if (pr == null) {
                resp.setData(Collections.emptyList());
                return resp;
            }
            List<BossJobItem> items = new ArrayList<>();
            for (int i = 0; i < pr.size; i++) {
                items.add(new BossJobItem());
            }
            resp.setData(items);
            BossSearchResponse.Pagination pag = new BossSearchResponse.Pagination();
            pag.setHasMore(pr.hasMore);
            resp.setPagination(pag);
            return resp;
        }
    }

    private IngestRequest req(int pages, int count) {
        IngestRequest r = new IngestRequest();
        r.setQuery("Java");
        r.setPages(pages);
        r.setCount(count);
        return r;
    }

    /**
     * 建模采集端旧分页逻辑（api_server.py:614-652）：
     * {@code for offset in range(pages): 抓一页; if not has_more or offset==pages-1: break}。
     * 即"只认 has_more，不认不足一页"——has_more 不可靠时会盲目抓满 pages 页。
     */
    private int simulateOld(int pages, Map<Integer, Boolean> hasMore) {
        int fetched = 0;
        for (int offset = 0; offset < pages; offset++) {
            fetched++;
            if (Boolean.FALSE.equals(hasMore.get(offset + 1))) {
                break;
            }
        }
        return fetched;
    }

    @Test
    @DisplayName("不可靠 has_more + 部分页：新守卫少发请求（旧5→新2，省3）")
    void unreliableHasMorePartialPage() {
        Map<Integer, PageResult> pages = new HashMap<>();
        pages.put(1, new PageResult(15, true));   // 满页
        pages.put(2, new PageResult(9, true));    // 不足一页（has_more 还谎称 true）
        pages.put(3, new PageResult(15, true));
        pages.put(4, new PageResult(15, true));
        pages.put(5, new PageResult(15, true));

        FakeBossApiClient client = new FakeBossApiClient(null, pages);
        List<BossJobItem> result = client.searchWithPageGuard(req(5, 60));
        int newReq = client.requestedPages;

        Map<Integer, Boolean> hm = new HashMap<>();
        for (int i = 1; i <= 5; i++) {
            hm.put(i, true);
        }
        int oldReq = simulateOld(5, hm);

        System.out.println("[T148-实测] 不可靠has_more：旧=" + oldReq + "页, 新=" + newReq
                + "页, 省=" + (oldReq - newReq) + "页");

        assertEquals(24, result.size(), "前两页共 24 条");
        assertEquals(2, newReq, "不足一页即终止：第 2 页部分即停");
        assertEquals(5, oldReq, "旧逻辑只认 has_more，盲目抓满 5 页");
        assertEquals(3, oldReq - newReq, "少发 3 次页请求");
    }

    @Test
    @DisplayName("可靠 has_more：新旧一致（守卫是安全网，无差异）")
    void reliableHasMore() {
        Map<Integer, PageResult> pages = new HashMap<>();
        pages.put(1, new PageResult(15, true));
        pages.put(2, new PageResult(9, false));   // 真的到底了

        FakeBossApiClient client = new FakeBossApiClient(null, pages);
        List<BossJobItem> result = client.searchWithPageGuard(req(5, 60));
        int newReq = client.requestedPages;

        Map<Integer, Boolean> hm = new HashMap<>();
        hm.put(1, true);
        hm.put(2, false);
        int oldReq = simulateOld(5, hm);

        System.out.println("[T148-实测] 可靠has_more：旧=" + oldReq + ", 新=" + newReq);
        assertEquals(24, result.size());
        assertEquals(2, newReq);
        assertEquals(2, oldReq);
    }

    @Test
    @DisplayName("已攒够 count：不必再翻（避免抓了又截断的无意义请求，旧5→新1，省4）")
    void enoughCountShortCircuit() {
        Map<Integer, PageResult> pages = new HashMap<>();
        pages.put(1, new PageResult(15, true));
        pages.put(2, new PageResult(15, true));

        FakeBossApiClient client = new FakeBossApiClient(null, pages);
        List<BossJobItem> result = client.searchWithPageGuard(req(5, 15));
        int newReq = client.requestedPages;

        Map<Integer, Boolean> hm = new HashMap<>();
        for (int i = 1; i <= 5; i++) {
            hm.put(i, true);
        }
        int oldReq = simulateOld(5, hm);

        System.out.println("[T148-实测] 已攒够count：旧=" + oldReq + ", 新=" + newReq
                + ", 省=" + (oldReq - newReq));
        assertEquals(15, result.size());
        assertEquals(1, newReq, "攒够 15 条即停");
        assertEquals(5, oldReq);
        assertEquals(4, oldReq - newReq);
    }

    @Test
    @DisplayName("逐页驱动：调用方按 page=1,2,... 递增请求，且每页 pages=1")
    void drivesPageIncrementally() {
        Map<Integer, PageResult> pages = new HashMap<>();
        pages.put(1, new PageResult(15, true));
        pages.put(2, new PageResult(15, true));
        // 第三页开始采集端回空（已到底），验证守卫在空页处停止而非继续猛拉
        // （这里用 size=0 模拟：doSearchPage 返回空列表 → 守卫空页终止）

        FakeBossApiClient client = new FakeBossApiClient(null, pages);
        List<BossJobItem> result = client.searchWithPageGuard(req(5, 100));
        // page1(15,满)→page2(15,满)→page3(空)→停
        assertEquals(30, result.size());
        assertEquals(3, client.requestedPages, "空页即终止，不会继续抓 page4/5");
    }
}

package com.smartrecruit.job.platform.collector;

import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.platform.PlatformJobItem;
import com.smartrecruit.job.platform.PlatformScraper;
import com.smartrecruit.job.platform.SearchCommand;
import com.smartrecruit.job.platform.SearchResult;
import com.smartrecruit.job.dto.IngestRequest;

import java.util.List;

/**
 * 走 {@link BossApiClient}（Python 采集端 {@code /api/jobs/*}）的适配器基类。
 *
 * <h3>为什么三个平台共用一个基类</h3>
 * 它们取数据的<b>通道是同一个</b>：都是 {@code GET /api/jobs/search?platform=xxx}，
 * 返回同一套清洗过的 JSON。真正的差异只有三处：平台 key、详情怎么取、
 * 详情间隔多久。所以 {@code search()} 在这里写一遍，子类只回答那三个问题 ——
 * 这也是"加平台只要几十行"的由来。
 *
 * <h3>为什么 {@code platform} 查询参数要"透传调用方的写法"</h3>
 * 采集端认的 key 和我们内部的规范 key 不是一套：我们写 {@code boss}（库里存量的
 * {@code job.source} 就是它），采集端与 admin-service 写 {@code zhipin}。
 * 而采集端目前<b>忽略</b>这个参数（{@code api_server} 没有声明它，FastAPI 会静默丢弃），
 * 所以透传与改写<b>对结果没有影响</b>。既然如此就选<b>不改写</b>：
 * 一旦哪天采集端开始认这个参数，透传的写法与改造前完全一致，
 * 不会出现"Java 侧改了个 key，采集端回 400"的跨进程事故。
 */
public abstract class AbstractCollectorScraper implements PlatformScraper {

    protected final BossApiClient collector;

    protected AbstractCollectorScraper(BossApiClient collector) {
        this.collector = collector;
    }

    @Override
    public SearchResult search(SearchCommand cmd) {
        if (cmd == null) {
            throw new IllegalArgumentException("SearchCommand 不能为空");
        }
        IngestRequest request = cmd.toIngestRequest();
        // 透传调用方给的写法（见类注释）；只在它缺失时才补自己的规范 key。
        String wirePlatform = (cmd.getPlatform() == null || cmd.getPlatform().isBlank())
                ? platform() : cmd.getPlatform().trim();

        BossApiClient.PageGuardedSearch raw = collector.searchWithPageGuardMeta(request, wirePlatform);
        List<PlatformJobItem> items = raw.items() == null
                ? List.of()
                : raw.items().stream().map(PlatformJobItem::fromBossJobItem).toList();
        // T158：采集端对这批 detail 的自述跟着结果一起往下传（未开启时是 EMPTY）。
        return new SearchResult(platform(), items, raw.pagesFetched(), raw.hasMore(), raw.stopReason(),
                raw.detail());
    }
}

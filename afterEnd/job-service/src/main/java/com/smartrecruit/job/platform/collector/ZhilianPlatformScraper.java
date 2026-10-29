package com.smartrecruit.job.platform.collector;

import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.platform.DetailCapability;
import com.smartrecruit.job.platform.DetailCommand;
import com.smartrecruit.job.platform.PlatformJobItem;
import com.smartrecruit.job.platform.Platforms;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 智联招聘适配器（T151 阶段 B 迁入）。
 *
 * <h3>它为什么这么短</h3>
 * 智联的<b>检索响应自带正文</b>（{@code jobDetailData.position.desc.description}，
 * 实测 20/20 有内容），所以它没有"详情"这一步：{@code detailCapability = NONE}，
 * 入库时直接用列表里那条的 {@code description}。这不是"还没实现"，
 * 是<b>这个平台本来就不需要</b>。
 *
 * <p>它替掉的判断是 {@code JobIngestServiceImpl} 里
 * {@code if (!PLATFORM_BOSS.equalsIgnoreCase(key.platform())) { 直接用列表正文 }}</p>
 * —— 那段代码的真实含义就是"非 BOSS 平台没有 per_id 详情"，现在由能力枚举表达。
 *
 * <h3>为什么采集端对它的 detail 端点回 501，这里却直接返回 empty</h3>
 * 采集端的 {@code PLATFORM_DETAIL_NOT_WIRED}（HTTP 501）语义是"这个平台没接详情"。
 * 明知道会 501 还去发一次请求，等于把一次跨进程往返换成一句固定的废话 ——
 * 而且这一次失败会被计进 {@code failed}，让"失败数"失去含义。
 * 所以这里在<b>本地</b>就回答"没有详情"，一个请求都不发。
 */
@Slf4j
@Component
public class ZhilianPlatformScraper extends AbstractCollectorScraper {

    public ZhilianPlatformScraper(BossApiClient collector) {
        super(collector);
    }

    @Override
    public String platform() {
        return Platforms.ZHILIAN;
    }

    @Override
    public DetailCapability detailCapability() {
        return DetailCapability.NONE;
    }

    @Override
    public Optional<String> detailKey(DetailCommand cmd) {
        return Optional.empty();
    }

    @Override
    public Optional<PlatformJobItem> detail(DetailCommand cmd) {
        // 不是失败，是"这个平台没有详情这一步"。
        return Optional.empty();
    }

    /**
     * 正常路径不会调到：{@code detailCapability=NONE} 时上游根本不会发起详情轮。
     * 真被调到说明编排层有人绕过了能力判断 —— 记一条 WARN 但不睡，
     * 因为"等 3 秒再发现没东西可做"只会让批处理变慢。
     */
    @Override
    public void pauseBeforeDetail(String reason) {
        log.warn("[T151] 智联没有详情端点，却收到了详情间隔请求（{}）：上游应先用 detailCapability() 判一次", reason);
    }
}

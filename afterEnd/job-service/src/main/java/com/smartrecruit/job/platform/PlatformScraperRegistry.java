package com.smartrecruit.job.platform;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 平台注册表：{@code List<PlatformScraper>} → {@code Map<String, PlatformScraper>}（T151）。
 *
 * <h3>"加一个平台只要一个类 + 一行注册"这句话，靠的就是这个类</h3>
 * Spring 会把所有 {@link PlatformScraper} 实现注入进来（按 {@code @Component} 自动发现），
 * 这里做成 map，{@code JobIngestServiceImpl} 只按 {@code request.getPlatform()} 取。
 * 也就是说：<b>新平台不需要改本类，也不需要改任何编排代码</b>，写一个类就够了。
 * （{@code FakePlatformScraper} 就是对这个性质的验收 —— 它没有改动任何既有文件。）
 *
 * <h3>三条不能省的防御</h3>
 * <ol>
 *   <li><b>重复注册直接启动失败</b>：两个实现声称同一个 {@code platform()}
 *       （比如复制粘贴忘了改返回值），map 后写的会静默覆盖前一个 ——
 *       表现是"某个平台的行为突然变成另一个平台的"，且没有任何日志线索。
 *       启动期抛异常，比运行期查一周便宜。</li>
 *   <li><b>一个 scraper 都没有也启动失败</b>：那说明包扫描路径错了或依赖丢了，
 *       此时服务"能起但采集全废"，最糟的一种状态。</li>
 *   <li><b>查不到平台时把"有哪些平台"写进错误消息</b>：运维看到
 *       {@code 没有注册 fake2 平台的 scraper} 的第一反应是"那现在支持哪些？"。
 *       错误消息里直接给出列表，省一次翻代码。</li>
 * </ol>
 *
 * <h3>为什么 key 要过 {@link Platforms#normalize}</h3>
 * admin-service 下发的是 {@code zhipin}，job-service 内部与库里用的是 {@code boss}。
 * 不归一的话，同一个平台会有两个 key，而查表时只会命中其中一个 ——
 * 症状是"管理端发起的采集报『不支持的平台』，页面上手动触发的却正常"。
 */
@Slf4j
@Component
public class PlatformScraperRegistry {

    private final Map<String, PlatformScraper> scrapers;

    public PlatformScraperRegistry(List<PlatformScraper> discovered) {
        if (discovered == null || discovered.isEmpty()) {
            throw new IllegalStateException(
                    "没有发现任何 PlatformScraper：job-service 的采集链路无法工作。"
                            + "检查 com.smartrecruit.job.platform 包是否被扫描、以及各 scraper 是否带 @Component");
        }
        Map<String, PlatformScraper> byKey = new LinkedHashMap<>();
        for (PlatformScraper scraper : discovered) {
            String raw = scraper.platform();
            if (raw == null || raw.isBlank()) {
                throw new IllegalStateException(
                        "PlatformScraper " + scraper.getClass().getName() + " 的 platform() 返回空值");
            }
            String key = Platforms.normalize(raw);
            PlatformScraper previous = byKey.putIfAbsent(key, scraper);
            if (previous != null) {
                throw new IllegalStateException(String.format(
                        "平台 %s 被注册了两次：%s 与 %s。两个实现声称同一个 platform() 会让"
                                + "先注册的那个被静默覆盖 —— 请改掉其中一个的 platform() 或去掉 @Component",
                        key, previous.getClass().getName(), scraper.getClass().getName()));
            }
        }
        this.scrapers = Collections.unmodifiableMap(byKey);
        log.info("[T151] 平台注册表装配完成：{}（{} 个适配器）", scrapers.keySet(), scrapers.size());
    }

    /**
     * 取指定平台的适配器。
     *
     * @param platform 原始平台名（{@code boss} / {@code zhipin} / {@code liepin} / {@code zhilian}…），
     *                 允许 null / 空白（按 {@link Platforms#DEFAULT} 处理）
     * @throws PlatformFailures.PlatformUnavailableException 没有这个平台的适配器
     */
    public PlatformScraper require(String platform) {
        String key = Platforms.normalize(platform);
        PlatformScraper scraper = scrapers.get(key);
        if (scraper == null) {
            throw new PlatformFailures.PlatformUnavailableException(key, String.format(
                    "没有注册 %s 平台的 scraper（已注册：%s）。新增平台请实现 PlatformScraper 并加 @Component —— "
                            + "不需要改本类，也不需要改入库编排", key, platforms()));
        }
        return scraper;
    }

    /** 是否支持该平台（不抛异常版本，用于"要不要走老分支"这类探测）。 */
    public boolean supports(String platform) {
        return scrapers.containsKey(Platforms.normalize(platform));
    }

    /** 已注册的平台 key（排好序，便于日志与错误消息稳定可比）。 */
    public Collection<String> platforms() {
        return new TreeSet<>(scrapers.keySet());
    }
}

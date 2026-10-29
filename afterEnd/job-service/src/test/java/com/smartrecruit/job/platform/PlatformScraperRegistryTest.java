package com.smartrecruit.job.platform;

import com.smartrecruit.job.platform.collector.BossPlatformScraper;
import com.smartrecruit.job.platform.collector.LiepinPlatformScraper;
import com.smartrecruit.job.platform.collector.ZhilianPlatformScraper;
import com.smartrecruit.job.platform.fake.FakePlatformScraper;
import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.service.impl.DetailPacer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T151 验收③之一：<b>注册表装配</b>（缺 scraper 时给出明确报错）。
 *
 * <p>这一组用例守的是"加平台"这件事的两个边界：
 * <ul>
 *   <li>写一个类就能被装配进来（{@code platforms()} 里能看到它）；</li>
 *   <li>写错了要在<b>启动期</b>就炸，而不是运行期静默降级 ——
 *       复制粘贴忘了改 {@code platform()} 是这类改动最常见的错。</li>
 * </ul>
 */
class PlatformScraperRegistryTest {

    private final BossApiClient collector = new BossApiClient(RestClient.builder().build());
    private final DetailPacer pacer = new DetailPacer();

    @Test
    @DisplayName("R1 三个真实适配器装配后：key 可查、别名归一、顺序稳定")
    void assemblesRealScrapers() {
        PlatformScraperRegistry registry = registryOf(
                new BossPlatformScraper(collector, pacer),
                new LiepinPlatformScraper(collector, pacer),
                new ZhilianPlatformScraper(collector));

        assertEquals(List.of("boss", "liepin", "zhilian"), List.copyOf(registry.platforms()));
        assertEquals(Platforms.BOSS, registry.require("boss").platform());
        // admin-service 下发的是 zhipin，必须能查到 BOSS 适配器
        assertSame(registry.require("boss"), registry.require("zhipin"));
        // 大小写/空白不该影响查表
        assertSame(registry.require("boss"), registry.require("  BOSS  "));
        // 缺省（null）按 boss 处理，与 T23 之前的行为一致
        assertSame(registry.require("boss"), registry.require(null));
        assertTrue(registry.supports("liepin"));
        assertFalse(registry.supports("51job"));
    }

    @Test
    @DisplayName("R2 加一个类就能接入：Fake 平台不改注册表也出现在 platforms() 里")
    void newScraperIsPickedUpWithoutTouchingRegistry() {
        PlatformScraperRegistry registry = registryOf(
                new BossPlatformScraper(collector, pacer),
                new LiepinPlatformScraper(collector, pacer),
                new ZhilianPlatformScraper(collector),
                new FakePlatformScraper());

        assertTrue(registry.platforms().contains("fake"), "新增实现应当自动进入注册表");
        assertEquals("fake", registry.require("fake").platform());
    }

    @Test
    @DisplayName("R3 缺 scraper：报错里必须带「已注册有哪些」，并算整站失败")
    void missingScraperFailsLoudlyWithAvailableList() {
        PlatformScraperRegistry registry = registryOf(new BossPlatformScraper(collector, pacer));

        PlatformFailures.PlatformUnavailableException error =
                assertThrows(PlatformFailures.PlatformUnavailableException.class,
                        () -> registry.require("zhilian"));

        String message = error.getMessage();
        assertTrue(message.contains("zhilian"), "要说清是哪个平台：" + message);
        assertTrue(message.contains("boss"), "要告诉运维现在有哪些平台：" + message);
        assertTrue(message.contains("PlatformScraper"), "要指出扩展点在哪：" + message);
        assertEquals("zhilian", error.getPlatform());
        // 查不到平台 → 整批都不必跑（PlatformFailures.classify 的约定）
        assertEquals(PlatformFailures.Level.WHOLE_SITE, PlatformFailures.classify(error));
    }

    @Test
    @DisplayName("R4 两个实现声称同一个 platform()：启动期就炸，不许静默覆盖")
    void duplicatePlatformFailsFast() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> registryOf(new BossPlatformScraper(collector, pacer), new ImpostorBossScraper()));
        assertTrue(error.getMessage().contains("boss"), error.getMessage());
        assertTrue(error.getMessage().contains("两次"), error.getMessage());
    }

    @Test
    @DisplayName("R5 一个适配器都没有：启动期报错（而不是能起但采集全废）")
    void emptyRegistryFailsFast() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> registryOf());
        assertTrue(error.getMessage().contains("PlatformScraper"), error.getMessage());
    }

    @Test
    @DisplayName("R6 platform() 返回空白：启动期报错")
    void blankPlatformFailsFast() {
        PlatformScraper blank = new StubScraper("   ");
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> registryOf(blank));
        assertTrue(error.getMessage().contains("platform()"), error.getMessage());
    }

    private static PlatformScraperRegistry registryOf(PlatformScraper... scrapers) {
        return new PlatformScraperRegistry(List.of(scrapers));
    }

    /** 与 Boss 抢同一个 key 的实现（模拟"复制粘贴忘改 platform()"）。 */
    private static final class ImpostorBossScraper extends StubScraper {
        ImpostorBossScraper() {
            super(Platforms.BOSS);
        }
    }

    /** 最小可用实现：只为测注册表，别的一律不做。 */
    private static class StubScraper implements PlatformScraper {
        private final String platform;

        StubScraper(String platform) {
            this.platform = platform;
        }

        @Override
        public String platform() {
            return platform;
        }

        @Override
        public SearchResult search(SearchCommand cmd) {
            return new SearchResult(platform, List.of(), 0, false, SearchResult.StopReason.EMPTY_PAGE);
        }

        @Override
        public java.util.Optional<PlatformJobItem> detail(DetailCommand cmd) {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<String> detailKey(DetailCommand cmd) {
            return java.util.Optional.empty();
        }

        @Override
        public DetailCapability detailCapability() {
            return DetailCapability.NONE;
        }

        @Override
        public void pauseBeforeDetail(String reason) {
            // 无间隔
        }
    }
}

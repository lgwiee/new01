package com.smartrecruit.job.budget;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T168 配置守卫：<b>真的从 application.yaml 绑一遍</b>，证明三档额度生效、boss 没被放宽。
 *
 * <h3>为什么不能只测 {@code new CrawlBudgetProperties()} 再手工 set</h3>
 * 手工 set 只能证明"setter 能用"，证明不了 yaml 里那三行有没有被 Spring 绑上。
 * 而 Spring 的宽松绑定在键名写错（{@code platform} 少了 s、{@code list-pages} 少个 -per-day）时
 * <b>既不报错也不提示</b> —— 结果是三个平台全都静默回落到兜底的 60/150：
 * 猎聘/智联看起来"配了"，实际没生效，而 boss 蒙在鼓里被当成唯一的尺度。
 * 这种故障只在"某天发现猎聘还是能跑 300 但额度条显示 150"时才被人发现。
 *
 * <h3>为什么这条也是 boss 风控红线的守门人</h3>
 * 60/150 是<b>风控红线</b>（详情 15~25s/条 ⇒ 150 条 ≈ 连续 50~60 分钟），不是运营数。
 * 有人为了"多抓点"把 yaml 里的 boss 改大时，本用例会直接失败 ——
 * 这是把"不许放宽"从注释变成可执行断言。
 */
class CrawlBudgetYamlT168Test {

    @Test
    @DisplayName("application.yaml 绑定：boss 60/150（不许放宽）、猎聘 120/300、智联 120/150")
    void bindsPerPlatformQuotasFromRealYaml() throws Exception {
        CrawlBudgetProperties properties = bindFromApplicationYaml();

        assertTrue(properties.isEnabled(), "额度闸门默认必须是开着的");
        assertEquals("Asia/Shanghai", properties.getZone());

        // ⚠️ boss：风控红线，一个数都不许动
        assertEquals(60, properties.listLimitOf("boss"), "BOSS 列表页额度被改了 —— 这是风控红线，不是运营参数");
        assertEquals(150, properties.detailLimitOf("boss"), "BOSS 详情页额度被改了 —— 150 ≈ 连续打 50~60 分钟，调高就是拿封号换产量");

        // 猎聘：httpx 直连，可放宽
        assertEquals(120, properties.listLimitOf("liepin"));
        assertEquals(300, properties.detailLimitOf("liepin"));

        // 智联：JD 走本地提取，详情很少用
        assertEquals(120, properties.listLimitOf("zhilian"));
        assertEquals(150, properties.detailLimitOf("zhilian"));

        // 别名也要能查到同一档（否则 admin-service 传 zhipin 就会回落兜底）
        assertEquals(60, properties.listLimitOf("zhipin"));
        assertEquals(150, properties.detailLimitOf("zhipin"));

        // 三个平台的配置确实来自 platforms 段，而不是"全都回落了兜底"
        assertTrue(properties.getPlatforms().containsKey("liepin"), "platforms 段没绑上，全在吃兜底值");
        assertTrue(properties.getPlatforms().containsKey("zhilian"), "platforms 段没绑上，全在吃兜底值");
    }

    private static CrawlBudgetProperties bindFromApplicationYaml() throws Exception {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> sources = loader.load("application", new ClassPathResource("application.yaml"));

        StandardEnvironment environment = new StandardEnvironment();
        // addLast：让真实 yaml 覆盖 test/resources 下的任何同名项（目前没有，但别留隐患）
        sources.forEach(environment.getPropertySources()::addLast);

        return Binder.get(environment)
                .bind("crawl.budget", Bindable.of(CrawlBudgetProperties.class))
                .orElseThrow(() -> new IllegalStateException("application.yaml 里没有 crawl.budget 段"));
    }
}

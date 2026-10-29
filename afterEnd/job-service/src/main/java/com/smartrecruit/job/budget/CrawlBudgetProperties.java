package com.smartrecruit.job.budget;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.ZoneId;

/**
 * T147：每日采集页数额度配置。
 *
 * <h3>为什么是两个数字而不是一个</h3>
 * 列表页与详情页的风控风险<b>差一个量级</b>：列表页可以 3–5s 一翻，
 * 详情页是 15–25s 一条（见 {@code AdminCrawlTimingProperties} 与采集端的红线）。
 * 合成一个"页"会让"今天还剩 20 页"这种文案失去意义 ——
 * 20 个列表页很安全，20 个详情页可能已经踩到风控边上。
 *
 * <h3>为什么默认值不放在代码常量里</h3>
 * 额度是**运营参数**，不是业务规则：BOSS 风控松紧会变，改额度不应该重新打包。
 * 但代码里必须有一个兜底默认值（{@link #listPagesPerDay} 等的初始值），
 * 这样配置缺失时行为仍然是"有额度"，而不是"零额度直接拒绝所有采集"。
 */
@Data
@Component
@ConfigurationProperties(prefix = "crawl.budget")
public class CrawlBudgetProperties {

    /**
     * 总开关。关掉后仍会写预占单（保留审计痕迹），但不做额度校验。
     *
     * <p>默认 <b>true</b>：这是 P0 的防超支闸门，默认必须是"开"。
     * 关掉它的唯一正当理由是"额度表还没建、要先把服务拉起来"，
     * 那种场景下也应该尽快建表而不是长期关着。
     */
    private boolean enabled = true;

    /** 列表页每日额度。60 页 ≈ 900 条（BOSS 15 条/页）。 */
    private int listPagesPerDay = 60;

    /** 详情页每日额度。150 条 ≈ 连续打 50–60 分钟（15–25s 间隔）。 */
    private int detailPagesPerDay = 150;

    /**
     * 额度归属日所用的时区。
     *
     * <p><b>必须是后端算，不能用 MySQL 的 CURDATE()</b>：那取的是连接上的
     * {@code serverTimezone}，配置一改（比如换成 UTC）就会在每天 08:00 前后跨错天，
     * 而错误的表现是"额度半夜莫名其妙重置"——这种问题几乎不可能靠看日志发现。
     */
    private String zone = "Asia/Shanghai";

    public ZoneId zoneId() {
        return ZoneId.of(zone);
    }
}

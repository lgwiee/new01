package com.smartrecruit.job.budget;

import com.smartrecruit.job.platform.Platforms;
import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * T147：每日采集页数额度配置；T168 起<b>按平台</b>分开。
 *
 * <h3>为什么是两个数字而不是一个</h3>
 * 列表页与详情页的风控风险<b>差一个量级</b>：列表页可以 3–5s 一翻，
 * 详情页是 15–25s 一条（见 {@code AdminCrawlTimingProperties} 与采集端的红线）。
 * 合成一个"页"会让"今天还剩 20 页"这种文案失去意义 ——
 * 20 个列表页很安全，20 个详情页可能已经踩到风控边上。
 *
 * <h3>T168：为什么还要按平台再分一层</h3>
 * 60/150 这两个数的<b>依据只有 BOSS</b>：详情 15–25s/条 ⇒ 150 条 ≈ 连续打 50–60 分钟。
 * 另外两个平台根本不适用这把尺子：
 * <ul>
 *   <li><b>liepin</b> —— httpx 直连，不受 BOSS 那套节奏约束，可以放宽；</li>
 *   <li><b>zhilian</b> —— T165 起 JD 靠 {@code raw_text} 本地提取，<b>详情 0 成本</b>。</li>
 * </ul>
 * 改造前三者共用一个池子，2026-11-03 晚上的实际后果是：智联本地提取白拿了约 100 条 JD、
 * 一页详情没花，猎聘把详情额度花到 150/150 触顶，<b>BOSS 一条都跑不了</b>。
 * 一个平台的花法决定另一个平台能不能干活 —— 这不是额度不够，是记账口径错了。
 *
 * <p><b>⚠️ boss 的 60/150 是风控红线，不是运营数</b>：本类允许按平台配，
 * 但 boss 那一档在任何情况下都不许往上调（调了就是拿账号安全换产量）。
 *
 * <h3>为什么默认值不放在代码常量里</h3>
 * 额度是**运营参数**，不是业务规则：平台风控松紧会变，改额度不应该重新打包。
 * 但代码里必须有一个兜底默认值（{@link #listPagesPerDay} 等的初始值），
 * 这样配置缺失时行为仍然是"有额度"，而不是"零额度直接拒绝所有采集"。
 */
@Slf4j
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

    /**
     * 列表页每日额度 —— <b>缺平台配置时的兜底值</b>（T168 之后它主要起这个作用）。
     *
     * <p>60 页 ≈ 900 条（BOSS 15 条/页）。取值口径按 BOSS 定，因为 BOSS 是最紧的那个：
     * 兜底取最紧的，出错的方向是"少干活"，不会"超支"。
     */
    private int listPagesPerDay = 60;

    /** 详情页每日额度 —— 缺平台配置时的兜底值。150 条 ≈ 连续打 50–60 分钟（15–25s 间隔）。 */
    private int detailPagesPerDay = 150;

    /**
     * 按平台的额度覆盖（T168）。key 用 {@link Platforms} 里的规范名（{@code boss}/{@code liepin}/{@code zhilian}）。
     *
     * <p><b>为什么是 Map 而不是三个固定字段</b>：加第四个平台时不该改这个类。
     * 但 key 必须走规范化（{@link Platforms#normalize}），否则配置里写 {@code zhipin}
     * 会得到一个"永远查不到"的键 —— 那正是本类设计要给 {@link #quota(String)} 挡住的坑。
     *
     * <p>缺某个平台时回落 {@link #listPagesPerDay} / {@link #detailPagesPerDay}，
     * 也就是"旧键仍作默认值"。这条兼容必须留着：配置漏了一项不该让服务起不来，
     * 也不该变成 0 额度。
     */
    private Map<String, PlatformQuota> platforms = new LinkedHashMap<>();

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

    /**
     * 取某平台的额度。平台名先规范化（{@code zhipin} → {@code boss}），
     * 查不到就用兜底值 —— <b>永远不返回 null、永远不返回 0 额度</b>。
     *
     * @param platform 平台名，允许 null / 空白（按 {@link Platforms#DEFAULT} 处理）
     */
    public PlatformQuota quota(String platform) {
        String key = Platforms.normalize(platform);
        PlatformQuota configured = platforms.get(key);
        if (configured == null) {
            return new PlatformQuota(listPagesPerDay, detailPagesPerDay);
        }
        // 平台配了但只写了一半（比如只给了 detail-pages-per-day）时，缺的那项仍回落兜底。
        // 判据是 "== null"（没写）而不是 "<= 0"：0 是一个合法且有用的运营值
        // （"今天这个平台停采"），把它当成"没写"就永远配不出 0。
        int list = configured.getListPagesPerDay() == null ? listPagesPerDay : configured.getListPagesPerDay();
        int detail = configured.getDetailPagesPerDay() == null ? detailPagesPerDay : configured.getDetailPagesPerDay();
        return new PlatformQuota(list, detail);
    }

    /** 该平台的额度上限（列表页）。 */
    public int listLimitOf(String platform) {
        return quota(platform).getListPagesPerDay();
    }

    /** 该平台的额度上限（详情页）。 */
    public int detailLimitOf(String platform) {
        return quota(platform).getDetailPagesPerDay();
    }

    /**
     * 启动时把生效的额度打进日志。
     *
     * <p>理由与 T154 的 {@code job.crawl.detail-via-bridge.enabled} 同一条：
     * Spring 的宽松绑定写错前缀/键名时<b>既不报错也不提示</b>，
     * 只看"进程起来了"永远查不出"配置其实是兜底值"。这条日志是唯一的证伪手段。
     */
    @PostConstruct
    void logEffectiveQuotas() {
        log.info("[T168] 采集额度生效值：enabled={}, zone={}, 兜底 列表 {}/详情 {}",
                enabled, zone, listPagesPerDay, detailPagesPerDay);
        for (String platform : new String[]{Platforms.BOSS, Platforms.LIEPIN, Platforms.ZHILIAN}) {
            PlatformQuota q = quota(platform);
            log.info("[T168]   平台 {}：列表 {}/天，详情 {}/天{}",
                    platform, q.getListPagesPerDay(), q.getDetailPagesPerDay(),
                    platforms.containsKey(platform) ? "" : "（未单独配置，用兜底值）");
        }
    }

    /**
     * 一个平台的额度对（列表页 / 详情页）。
     *
     * <p>用独立类型而不是两个平铺字段：{@link #quota(String)} 要能整体返回，
     * 调用方不该自己去 {@code platforms.get(x).getA()} 再判空。
     */
    @Data
    public static class PlatformQuota {

        /**
         * 列表页/天。<b>用 Integer 是为了区分"没配"（null）与"配成 0"</b>：
         * 前者回落兜底值，后者表示"这个平台今天不采"。用 int 的话两者都是 0，
         * 就再也表达不出"停采"这个状态了。
         */
        private Integer listPagesPerDay;

        /** 详情页/天。同上：null = 没配（回落兜底），0 = 停采。 */
        private Integer detailPagesPerDay;

        public PlatformQuota() {
        }

        public PlatformQuota(int listPagesPerDay, int detailPagesPerDay) {
            this.listPagesPerDay = listPagesPerDay;
            this.detailPagesPerDay = detailPagesPerDay;
        }
    }
}

package com.smartrecruit.job.platform.collector;

import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.platform.DetailCapability;
import com.smartrecruit.job.platform.DetailCommand;
import com.smartrecruit.job.platform.PlatformJobItem;
import com.smartrecruit.job.platform.Platforms;
import com.smartrecruit.job.service.impl.DetailPacer;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 猎聘适配器（T151 阶段 B 迁入）。
 *
 * <h3>它替掉了什么</h3>
 * 改造前"猎聘走单条直取、不发搜索"这个决定写在 {@code JobIngestServiceImpl} 的
 * {@code isDirectDetailPlatform(target)} 里，而"猎聘的 id 从哪来"写在
 * {@code resolveDirectJobId} + {@code extractLiepinJobId} 里 —— 两处都在编排层。
 * 现在它们都收进本类：编排层只问 {@link #detailCapability()}，
 * 看到 {@link DetailCapability#BY_PLATFORM_ID} 就知道"这批不搜索，逐条直取"。
 *
 * <h3>为什么引用键有两个来源</h3>
 * 库里的 {@code source_job_id} 优先，抽不出才看 URL：
 * <ul>
 *   <li>{@code source_job_id} 是<b>入库时按同一套规则算出来并落库</b>的（T116），
 *       与判重用的是同一个值；URL 可能被后来的人工修正改过；</li>
 *   <li>URL 兜底是因为历史上有一批行 {@code source_job_id} 是 NULL（T116 之前入库的）。</li>
 * </ul>
 * 用库里的列，等于用"当初认定这条岗位是谁"的那个结论，不会因为 URL 变了而指向另一个岗位。
 *
 * <h3>为什么还要把 URL 一起带下去</h3>
 * 猎聘的详情页有 <b>{@code /job/} 与 {@code /a/}</b> 两种路径形态（库里 659 条两种都有），
 * 采集端在拿不到 url 时只能按 {@code /job/<id>.shtml} 模板拼 —— {@code /a/} 的那批会
 * 404 成"已下线"。所以把库里那一行的真实 URL 带过去（采集端自己会校验域名，
 * 非 {@code liepin.com} 或非 https 的会被它忽略，不存在 SSRF 面）。
 */
@Component
public class LiepinPlatformScraper extends AbstractCollectorScraper {

    /**
     * 从详情页 URL 里抠岗位 ID：{@code /job/1985458557.shtml} 与 {@code /a/80536725.shtml}
     * 两种路径并存。
     *
     * <p><b>为什么不复用 {@code SourceJobIdExtractor}</b>：那个类是为<b>判重</b>服务的，
     * 约束刻意收紧（必须 https、必须命中 {@code liepin.com}、必须 {@code .shtml}、
     * 数字 4~20 位）。判重宁可抽不出（退回 URL hash），也不许抽错 —— 抽错会把两个
     * 不同岗位合成一条。而回填这条路的失败代价不同：抽不出只是少补一条，
     * 抽错会被采集端当成 NOT_FOUND 打回来。所以这里用工单给的宽松形态，
     * {@code .html} / {@code .htm} 也认，且允许 {@code [0-9A-Za-z]}。
     */
    static final Pattern LIEPIN_JOB_ID_PATTERN = Pattern.compile("/(?:job|a)/([0-9A-Za-z]+)\\.s?html?");

    private final DetailPacer detailPacer;

    public LiepinPlatformScraper(BossApiClient collector, DetailPacer detailPacer) {
        super(collector);
        this.detailPacer = detailPacer;
    }

    @Override
    public String platform() {
        return Platforms.LIEPIN;
    }

    @Override
    public DetailCapability detailCapability() {
        return DetailCapability.BY_PLATFORM_ID;
    }

    @Override
    public Optional<String> detailKey(DetailCommand cmd) {
        if (cmd == null) {
            return Optional.empty();
        }
        if (cmd.getSourceJobId() != null && !cmd.getSourceJobId().isBlank()) {
            return Optional.of(cmd.getSourceJobId().trim());
        }
        return Optional.ofNullable(extractJobId(cmd.getSourceUrl()));
    }

    @Override
    public Optional<PlatformJobItem> detail(DetailCommand cmd) {
        Optional<String> key = detailKey(cmd);
        if (key.isEmpty()) {
            // 一个请求都不发（与 detailKey 的语义一致）：走到这里说明调用方没先判。
            throw new IllegalArgumentException("猎聘详情缺少 source_job_id 且 URL 里抽不出岗位 ID，未发请求");
        }
        // url 一起传：{@code /a/<id>.shtml} 那批只有带真实 URL 才打得开
        // （见 BossApiClient#detailByPlatformId 的注释）。
        return Optional.ofNullable(PlatformJobItem.fromBossJobItem(
                collector.detailByPlatformId(platform(), key.get(), cmd.getSourceUrl())));
    }

    /** 猎聘档：3~5s（静态 HTML GET，与 BOSS 的详情接口不同源，风控成本差一个量级）。 */
    @Override
    public void pauseBeforeDetail(String reason) {
        detailPacer.pauseLiepin(reason);
    }

    /** 从猎聘 URL 抽岗位 ID（形态见 {@link #LIEPIN_JOB_ID_PATTERN}）。抽不出返回 null。 */
    public static String extractJobId(String sourceUrl) {
        if (sourceUrl == null || sourceUrl.isBlank()) {
            return null;
        }
        Matcher matcher = LIEPIN_JOB_ID_PATTERN.matcher(sourceUrl.trim());
        return matcher.find() ? matcher.group(1) : null;
    }
}

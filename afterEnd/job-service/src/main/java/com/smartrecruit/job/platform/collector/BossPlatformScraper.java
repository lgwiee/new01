package com.smartrecruit.job.platform.collector;

import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.platform.DetailCapability;
import com.smartrecruit.job.platform.DetailCommand;
import com.smartrecruit.job.platform.PlatformJobItem;
import com.smartrecruit.job.platform.Platforms;
import com.smartrecruit.job.service.impl.DetailPacer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * BOSS 直聘适配器（T151 阶段 A 迁入）。
 *
 * <h3>它替掉了什么</h3>
 * 改造前 {@code JobIngestServiceImpl} 里"这条要对 BOSS 取详情"这件事是靠
 * {@code if (!PLATFORM_BOSS.equalsIgnoreCase(key.platform()))} 和
 * {@code bossApiClient.supportsPerIdDetail()} 两处判断表达的 —— 平台名写在编排层。
 * 现在编排层问 {@link #detailCapability()} 和 {@link #supportsPerIdDetail()}，
 * BOSS 的名字只出现在本文件里。
 *
 * <h3>两种详情请求，靠"有没有 security_id"自动选</h3>
 * <ul>
 *   <li>有 {@code security_id}（从搜索结果拿到的）→ {@code /api/jobs/detail?security_id=}
 *       （T113 的 per_id 路径，最省：只打目标那几条）；</li>
 *   <li>没有但有平台岗位 ID → {@code ?platform=boss&job_id=}
 *       （采集端升级后的新形态，按 id 直取）。</li>
 * </ul>
 * <b>限流不在这里做</b>：{@link #pauseBeforeDetail(String)} 由调用方在两次请求之间触发，
 * 理由与 {@code DetailPacer} 类注释一致（在这里 sleep 会让"重试一次"和"跑一批"
 * 都变得无法预测）。
 */
@Slf4j
@Component
public class BossPlatformScraper extends AbstractCollectorScraper {

    private final DetailPacer detailPacer;

    public BossPlatformScraper(BossApiClient collector, DetailPacer detailPacer) {
        super(collector);
        this.detailPacer = detailPacer;
    }

    @Override
    public String platform() {
        return Platforms.BOSS;
    }

    @Override
    public DetailCapability detailCapability() {
        return DetailCapability.BY_SECURITY_ID;
    }

    @Override
    public Optional<String> detailKey(DetailCommand cmd) {
        if (cmd == null || cmd.getSecurityId() == null || cmd.getSecurityId().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(cmd.getSecurityId().trim());
    }

    @Override
    public Optional<PlatformJobItem> detail(DetailCommand cmd) {
        Optional<String> key = detailKey(cmd);
        if (key.isEmpty()) {
            // 一个请求都不发：调用方本该先用 detailKey() 判过，走到这里是调用方的疏漏。
            throw new IllegalArgumentException("BOSS 详情缺少 security_id，未发请求");
        }
        return Optional.ofNullable(PlatformJobItem.fromBossJobItem(
                collector.detailBySecurityId(key.get())));
    }

    /** 采集端可能没升级（没有 {@code /api/jobs/detail}）—— 那就退回"按前缀批量取"。 */
    @Override
    public boolean supportsPerIdDetail() {
        return collector.supportsPerIdDetail();
    }

    /** BOSS 档：15~25s。<b>不得调低</b>（详见 {@link DetailPacer} 类注释）。 */
    @Override
    public void pauseBeforeDetail(String reason) {
        detailPacer.pause(reason);
    }
}

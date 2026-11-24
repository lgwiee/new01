package com.smartrecruit.admin.service;

import com.smartrecruit.admin.mapper.TitleFilterRuleAdminMapper;
import com.smartrecruit.common.utils.TitleFilterRule;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * T216：标题规则的进程内缓存（10 分钟）。
 *
 * <p>为什么必须缓存：采集入库是逐页、逐批调用的，每条岗位都查一次
 * {@code title_filter_rule} 就是 N+1；这张表是配置表，10 分钟的陈旧窗口可以接受。
 * 代价是改规则后最多 10 分钟才生效（本单没做管理页，改规则本来就是直接改库）。
 *
 * <p>失败降级：读库异常时保留上一份快照；连上一份都没有就按"无规则"处理，
 * 绝不让采集因为一张可选配置表而中断（与 job-service 查询侧同一口径）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TitleRuleCache {

    /** 工单写死的 10 分钟。 */
    static final long TTL_MS = 10L * 60L * 1000L;

    private final TitleFilterRuleAdminMapper mapper;

    private volatile Snapshot snapshot;

    /** 供单测重置缓存，避免测试之间互相污染。 */
    void clear() {
        snapshot = null;
    }

    public List<TitleFilterRule> flagRules() {
        return current().flagRules();
    }

    public List<TitleFilterRule> dropRules() {
        return current().dropRules();
    }

    private Snapshot current() {
        Snapshot seen = snapshot;
        long now = System.currentTimeMillis();
        if (seen != null && now < seen.expiresAt()) {
            return seen;
        }
        synchronized (this) {
            seen = snapshot;
            if (seen != null && now < seen.expiresAt()) {
                return seen;
            }
            Snapshot loaded;
            try {
                List<TitleFilterRule> flags = mapper.listEnabledFlagRules();
                List<TitleFilterRule> drops = mapper.listEnabledDropRules();
                loaded = new Snapshot(
                        flags == null ? List.of() : List.copyOf(flags),
                        drops == null ? List.of() : List.copyOf(drops),
                        System.currentTimeMillis() + TTL_MS);
                if (seen == null) {
                    log.info("[T216] 标题规则缓存已加载：flag={} 条, drop={} 条, 有效期 10 分钟",
                            loaded.flagRules().size(), loaded.dropRules().size());
                }
            } catch (Exception e) {
                log.warn("[T216] 读取标题规则失败，按上一份/无规则处理（采集不中断）：{}", e.getMessage());
                loaded = seen != null
                        ? new Snapshot(seen.flagRules(), seen.dropRules(), System.currentTimeMillis() + TTL_MS)
                        : new Snapshot(List.of(), List.of(), System.currentTimeMillis() + TTL_MS);
            }
            snapshot = loaded;
            return loaded;
        }
    }

    private record Snapshot(List<TitleFilterRule> flagRules,
                            List<TitleFilterRule> dropRules,
                            long expiresAt) {
    }
}

package com.smartrecruit.job.credibility;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 可信度评估需要的<b>跨岗位</b>数据，一次查全表后复用。
 *
 * <p>为什么需要它：有四个信号（NO_SKILL_TAGS / DUP_COMPANY_MANY_POSTS / VERIFIED_SOURCE）
 * 依赖"别的行"或"别的表"的数据。逐条岗位去查意味着列表页 10 条岗位打几十次 SQL，
 * 翻一页再打几十次 —— 这种 N+1 是最典型的性能坑。
 *
 * <p>做法：进列表页时一次性把这三类数据批量取回放进内存 Map/Set，
 * 之后每条岗位的评估都是纯内存查表，查询次数与分页、与页大小<b>无关</b>。
 *
 * <p>单条岗位（详情 / 可信度报告）场景也复用它，只是里面装的是"只查了这一条"的数据。
 */
public class CredibilityContext {

    /** jobId -> 该岗位的技能标签条数 */
    private final Map<Long, Integer> skillCountByJobId;

    /** 「公司名 + 标题」-> 同公司同名岗位的在招条数 */
    private final Map<String, Integer> dupCountByCompanyTitle;

    /** spider_log 里出现过的 url_hash 全集（= source_url 的 MD5） */
    private final Set<String> spiderUrlHashes;

    public CredibilityContext(Map<Long, Integer> skillCountByJobId,
                              Map<String, Integer> dupCountByCompanyTitle,
                              Set<String> spiderUrlHashes) {
        this.skillCountByJobId = skillCountByJobId == null ? new HashMap<>() : skillCountByJobId;
        this.dupCountByCompanyTitle = dupCountByCompanyTitle == null ? new HashMap<>() : dupCountByCompanyTitle;
        this.spiderUrlHashes = spiderUrlHashes == null ? new HashSet<>() : spiderUrlHashes;
    }

    /** 没有任何跨表数据的空上下文：所有"数出来"的信号都按最保守的 0 / 未命中处理。 */
    public static CredibilityContext empty() {
        return new CredibilityContext(new HashMap<>(), new HashMap<>(), new HashSet<>());
    }

    /**
     * 从 Mapper 的批量查询结果构建。
     *
     * @param skillRows {@code [{jobId: 219, cnt: 3}, ...]}
     * @param dupRows   {@code [{companyName: "x", title: "y", cnt: 4}, ...]}
     * @param hashes    spider_log 的全部 url_hash
     */
    public static CredibilityContext of(List<Map<String, Object>> skillRows,
                                        List<Map<String, Object>> dupRows,
                                        List<String> hashes) {
        Map<Long, Integer> skillCount = new HashMap<>();
        if (skillRows != null) {
            for (Map<String, Object> row : skillRows) {
                Object jobId = row.get("jobId");
                Object cnt = row.get("cnt");
                if (jobId instanceof Number && cnt instanceof Number) {
                    skillCount.put(((Number) jobId).longValue(), ((Number) cnt).intValue());
                }
            }
        }

        Map<String, Integer> dupCount = new HashMap<>();
        if (dupRows != null) {
            for (Map<String, Object> row : dupRows) {
                Object company = row.get("companyName");
                Object title = row.get("title");
                Object cnt = row.get("cnt");
                if (company != null && title != null && cnt instanceof Number) {
                    dupCount.put(dupKey(company.toString(), title.toString()), ((Number) cnt).intValue());
                }
            }
        }

        return new CredibilityContext(skillCount, dupCount,
                hashes == null ? new HashSet<>() : new HashSet<>(hashes));
    }

    /** 「公司名 + 标题」的复合键。用 \u0000 分隔——它不会出现在正常的公司名或标题里。 */
    public static String dupKey(String companyName, String title) {
        return (companyName == null ? "" : companyName) + '\u0000' + (title == null ? "" : title);
    }

    /** 该岗位的技能标签条数；查不到返回 0。 */
    public int skillCountOf(Long jobId) {
        if (jobId == null) {
            return 0;
        }
        return skillCountByJobId.getOrDefault(jobId, 0);
    }

    /** 同公司同名岗位的在招条数；查不到返回 0（注意：至少自己这一条，所以正常值是 1 起）。 */
    public int dupCountOf(String companyName, String title) {
        return dupCountByCompanyTitle.getOrDefault(dupKey(companyName, title), 0);
    }

    /** 该 URL 的 MD5 是否能在 spider_log 里找到 —— 即"这条确实来自真实采集"。 */
    public boolean hasSpiderRecord(String urlHash) {
        return urlHash != null && spiderUrlHashes.contains(urlHash);
    }

    public Set<String> getSpiderUrlHashes() {
        return Collections.unmodifiableSet(spiderUrlHashes);
    }
}

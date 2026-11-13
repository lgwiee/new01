package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;

/**
 * T117：求职端列表的分页响应（替代原来的 {@code IPage<JobListItemVO>}）。
 *
 * <h3>为什么不再直接用 MyBatis-Plus 的 IPage</h3>
 * 聚合之后有<b>两个</b>必须同时给出的总量，而 {@code IPage} 只能装一个 {@code total}：
 * <ul>
 *   <li>{@code total}    —— 聚合后的<b>卡片数</b>，分页组件要用它（第 3 页有没有取决于它）；</li>
 *   <li>{@code rawTotal} —— 聚合前的<b>行数</b>，用户看到的是"1519 个岗位里合并出 1460 张卡"。</li>
 * </ul>
 * 只给一个都会失真：只给 total，用户以为库里岗位变少了；只给 rawTotal，分页翻到后面是空白页。
 *
 * <h3>对既有消费方的兼容</h3>
 * 字段名与 {@code IPage} 序列化出来的 JSON <b>逐字相同</b>（records / total / size / current /
 * pages），只多一个 {@code rawTotal}：
 * <ul>
 *   <li>前端 {@code JobList.vue} 读 {@code res.data.records} / {@code res.data.total}，无需改动；</li>
 *   <li>match-service 的 {@code JobPageDTO} 只声明了 records / total 两个字段，
 *       未知字段由 Jackson 忽略（{@code FAIL_ON_UNKNOWN_PROPERTIES=false}）。</li>
 * </ul>
 * 少了 {@code orders / optimizeCountSql / searchCount / maxLimit / countId} 这几个内部字段 ——
 * 它们本来就没有任何消费方（是分页插件自己的开关）。
 */
@Data
public class JobListPageVO {

    /** 当前页的卡片（已聚合，代表行是 {@code last_seen_at} 最新那条）。 */
    private List<JobListItemVO> records;

    /** 聚合后的卡片总数 —— <b>分页组件用这个</b>。 */
    private long total;

    /** 聚合前的行数。{@code rawTotal >= total} 恒成立；两者相等时说明本批没有任何同城重复。 */
    private long rawTotal;

    private long current;

    private long size;

    /** 总页数，按 {@code total} 算（不是 rawTotal）。 */
    private long pages;

    /** T117：本次请求是否启用了聚合。{@code false} 时 {@code total == rawTotal}。 */
    private boolean dedupe;

    // ==================== T201：相关性统计与请求回显 ====================

    /**
     * 标题命中的<b>岗位条数（行口径）</b>，等于
     * {@code SELECT COUNT(*) FROM job WHERE status=1 AND title LIKE '%关键字%'}
     * （无其它筛选时；带其它筛选时是「命中行里标题命中的条数」）。
     *
     * <p><b>为什么不是卡片口径</b>：{@code total} 从 T117 起就是聚合后的卡片数，
     * 拿它去和 SQL 的 COUNT(*) 对账必然差几十条。这里用行口径，
     * 与 {@link #rawTotal} 同源：{@code titleHitCount + contentOnlyCount == rawTotal}。
     * 验收要的「标题命中 N = SQL COUNT」指的是这个字段，不是 total。
     */
    private long titleHitCount;

    /** 仅内容命中（标题未命中）的岗位条数，行口径。 */
    private long contentOnlyCount;

    /** 本次生效的 keywordScope（默认 all），供前端回显与验收对账。 */
    private String keywordScope;

    /** 本次是否勾选「只看标题命中」。 */
    private boolean onlyTitleMatch;

    /** 本次是否透出 filteredReason。 */
    private boolean includeFiltered;

    public static JobListPageVO of(List<JobListItemVO> records, long total, long rawTotal,
                                  long current, long size, boolean dedupe) {
        JobListPageVO vo = new JobListPageVO();
        vo.setRecords(records);
        vo.setTotal(total);
        vo.setRawTotal(rawTotal);
        vo.setCurrent(current);
        vo.setSize(size);
        vo.setPages(size <= 0 ? 0 : (total + size - 1) / size);
        vo.setDedupe(dedupe);
        return vo;
    }
}

package com.smartrecruit.job.util;

import com.smartrecruit.job.entity.Job;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T117：列表「展示层聚合」—— 把同城同名的重复岗位合并成一张卡片。
 *
 * <h3>为什么合并只做在展示层</h3>
 * 存量 59 组同 {@code source+title+company} 的重复里，38 组是「同一岗位挂在不同城市」
 * （平台给的是不同 jobId，属于真实独立岗位），21 组是「猎头在同城重复挂」。
 * 在数据层删任何一行都会让用户的 {@code application} / {@code match_record} 指向别处，
 * 所以这里只做「让人少看到几张重复卡」，一行数据都不动。
 *
 * <h3>聚合键为什么是四元组</h3>
 * {@code (source, title, company_name, city)}：
 * <ul>
 *   <li>少了 {@code city} 会把北京和深圳的两个真实岗位合成一个 —— 那是删数据，不是去重；</li>
 *   <li>{@code source} 必须在内：同岗位在 BOSS / 智联各有一条是正常的，
 *       合并掉等于替用户决定「只看一个平台」；</li>
 *   <li>{@code city} 用<b>原始值</b>（库里存的是「城市+下级地区」，如 {@code 北京朝阳区}）。
 *       所以「北京朝阳区」与「北京海淀区」<b>不会</b>被合并 —— 这是刻意的保守：
 *       宁可少合并，不可错合并。要按一级城市归一需要先经 {@link CityCatalog} 换算，
 *       那属于改变聚合口径，需单独确认。</li>
 * </ul>
 *
 * <h3>代表行怎么选</h3>
 * {@code last_seen_at} 最新的一条；并列取 {@code id} 最大。
 * 用 last_seen_at 而不是 published_at：后者是平台标的发布时间（可能为空、可能是几天前），
 * 前者是我们最后一次确认「它还在招」的时间 —— 代表行要在招且最新鲜。
 * 注意 {@code last_seen_at} 为 NULL 的按「最旧」处理（MySQL 对 DESC 的 NULL 也在末尾，口径一致）。
 *
 * <h3>组的顺序</h3>
 * 按<b>代表行</b>的 {@code published_at DESC, id DESC}（与列表原 SQL 的排序一致，
 * 且 NULL 排最后）。为什么不按「组内第一条出现的位置」：那样卡片上显示的
 * 「X 天前发布」会与它在页面里的位置对不上，翻页时更明显。
 */
public final class JobListAggregator {

    private JobListAggregator() {
    }

    /** key 分隔符：用不可见控制字符，避免 title 里真出现 '|' 导致不同岗位撞同一个 key。 */
    private static final String SEP = "\u0001";

    /**
     * 代表行：{@code last_seen_at} 最新，并列取 id 最大。
     *
     * <p>{@code nullsFirst} 在这里的含义是「NULL 最旧」—— 因为我们要取 {@code max}，
     * 把 null 排在前面，max 就永远不会选中它（除非全组都是 null，此时再退到 id 比较）。
     */
    private static final Comparator<Job> BY_FRESHNESS = Comparator
            .comparing(Job::getLastSeenAt, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(Job::getId, Comparator.nullsFirst(Comparator.naturalOrder()));

    /** 组的顺序：与列表 SQL 的 {@code ORDER BY published_at DESC, id DESC} 对齐，NULL 排最后。 */
    private static final Comparator<Group> BY_PUBLISHED = Comparator
            .comparing((Group g) -> g.representative().getPublishedAt(),
                    Comparator.nullsLast(Comparator.<java.time.LocalDateTime>reverseOrder()))
            .thenComparing(g -> g.representative().getId(),
                    Comparator.nullsLast(Comparator.<Long>reverseOrder()));

    /**
     * 把一个（已按展示顺序排好的）岗位列表聚合成分组列表。
     *
     * @param rows 全量候选行（**未分页**）；顺序不重要 —— 输出会按代表的 published_at 重排
     * @return 分组列表，已按展示顺序排序；输入为空时返回空列表（不返回 null）
     */
    public static List<Group> group(List<Job> rows) {
        return group(rows, BY_PUBLISHED);
    }

    /**
     * T201：带自定义组顺序的聚合。
     *
     * <p>列表搜了关键词时，SQL 已经把候选行按相关性排好了，但
     * {@code group()} 原来固定按 {@code published_at} 重排 —— 不加重载的话
     * 聚合路径会把「标题命中在前」冲掉，只有 {@code dedupe=false} 的路径生效，
     * 两条路径给出不同顺序。调用方传
     * {@code rank 升序 → byPublishedOrder()} 即可让两边口径一致。
     *
     * <p>原 {@link #group(List)} 仍固定用 {@link #byPublishedOrder()}，
     * 所有老调用方（含统计）行为<b>逐字不变</b>。
     */
    public static List<Group> group(List<Job> rows, Comparator<Group> groupOrder) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }

        // 第一层：同城同名的组（要合并的）
        Map<String, List<Job>> sameCity = new LinkedHashMap<>();
        // 第二层：同平台同名但**跨城**的统计（只用来给前端提示"另有 N 个城市也在招"）
        Map<String, Set<String>> citiesByTitle = new LinkedHashMap<>();
        Map<String, Integer> rowsByTitle = new LinkedHashMap<>();

        for (Job job : rows) {
            if (job == null || job.getId() == null) {
                continue;
            }
            // missingGroupKey 直接跳过聚合（不合并），但仍要算进跨城统计？——
            // 不：source/title/company 任一为空时，"同名"这个前提本身不成立，
            // 把它算进跨城统计会给出一个假的"另有 N 个城市"。
            String groupKey = groupKey(job);
            String titleKey = titleKey(job);
            if (groupKey == null) {
                // 单行自成一组的场景：仍然要出现在结果里，所以用 id 造一个唯一 key。
                // 这样"抽不出标题"的岗位不会凭空消失 —— 列表少一条比多一条更难排查。
                sameCity.computeIfAbsent("#" + job.getId(), k -> new ArrayList<>()).add(job);
                continue;
            }
            sameCity.computeIfAbsent(groupKey, k -> new ArrayList<>()).add(job);

            // titleKey 非空才统计跨城（它只要求 source+title+company，city 允许为空）
            if (titleKey != null) {
                citiesByTitle.computeIfAbsent(titleKey, k -> new LinkedHashSet<>())
                        .add(normalizeCity(job.getCity()));
                rowsByTitle.merge(titleKey, 1, Integer::sum);
            }
        }

        List<Group> groups = new ArrayList<>(sameCity.size());
        for (Map.Entry<String, List<Job>> entry : sameCity.entrySet()) {
            List<Job> members = entry.getValue();
            Job representative = members.stream().max(BY_FRESHNESS).orElse(members.get(0));

            // 同城的其它行（给前端"点击展开这 N 条"用）：排除代表行，保持原有顺序
            List<Job> sameCityOthers = new ArrayList<>(members.size() - 1);
            for (Job member : members) {
                if (!member.getId().equals(representative.getId())) {
                    sameCityOthers.add(member);
                }
            }

            String titleKey = titleKey(representative);
            int otherCities = 0;      // 跨城**行数**（工单口径）
            int otherCityCount = 0;   // 跨城**城市数**（前端文案"另有 N 个城市"）
            if (titleKey != null) {
                int allRows = rowsByTitle.getOrDefault(titleKey, members.size());
                Set<String> cities = citiesByTitle.getOrDefault(titleKey, Set.of());
                otherCities = Math.max(0, allRows - members.size());
                otherCityCount = Math.max(0, cities.size() - 1);
            }

            groups.add(new Group(representative, members.size(), otherCities, otherCityCount, sameCityOthers));
        }

        groups.sort(groupOrder == null ? BY_PUBLISHED : groupOrder);
        return groups;
    }

    /** T201：暴露原有的组排序键，供 Service 在相关性之后作为次级键拼接。 */
    public static Comparator<Group> byPublishedOrder() {
        return BY_PUBLISHED;
    }

    /**
     * 同城同名聚合键；{@code source/title/company/city} 任一为空时返回 {@code null}
     * （表示"不参与合并"）。
     *
     * <p>为什么 city 为空也不合并：city 为空的岗位全库可能有一批，
     * 按「空 == 空」合并会把天南海北不相干的岗位塞进一张卡里 —— 这正是要避免的错合并。
     *
     * <p><b>为什么统一转小写</b>：库里的标题大小写并不统一，实测同一城市同一公司同时存在
     * 「Java开发工程师」与「java开发工程师」、「JAVA开发工程师」——它们是同一个岗位，
     * 分成两张卡正是本单要治的重复。转小写对中文无影响，只影响英文部分，不会误合并。
     * 顺带让口径与数据库对齐：{@code job} 表的 collation 是 {@code utf8mb4_0900_ai_ci}
     * （不区分大小写），所以 {@code SELECT COUNT(DISTINCT source,title,company_name,city)}
     * 的口径也是不区分大小写的 —— 不转小写的话，接口算出的卡片数与 SQL 对不上账
     * （实测差 8 组，全部来自大小写差异）。
     */
    private static String groupKey(Job job) {
        if (isBlank(job.getSource()) || isBlank(job.getTitle())
                || isBlank(job.getCompanyName()) || isBlank(job.getCity())) {
            return null;
        }
        return normalize(job.getSource()) + SEP + normalize(job.getTitle()) + SEP
                + normalize(job.getCompanyName()) + SEP + normalize(job.getCity());
    }

    /** 跨城统计键（不含 city）；任一端为空返回 null。归一化规则与 {@link #groupKey} 一致。 */
    private static String titleKey(Job job) {
        if (isBlank(job.getSource()) || isBlank(job.getTitle()) || isBlank(job.getCompanyName())) {
            return null;
        }
        return normalize(job.getSource()) + SEP + normalize(job.getTitle()) + SEP
                + normalize(job.getCompanyName());
    }

    /**
     * key 归一化：去首尾空格 + 转小写。
     *
     * <p>{@code Locale.ROOT} 而不是 {@code Locale.getDefault()}：土耳其语环境下
     * {@code "I".toLowerCase()} 会变成 {@code "ı"}，同一份数据在不同机器上会算出不同的分组。
     * 这类 bug 只在服务器 locale 特殊时出现，排查成本极高。
     */
    private static String normalize(String s) {
        return s == null ? "" : s.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** 统计城市数时同样归一化，否则「北京」与「北京 」会被算成两个城市。 */
    private static String normalizeCity(String city) {
        return normalize(city);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * 聚合后的一个卡片组。
     *
     * @param representative 代表行（点击卡片进它的详情）
     * @param groupCount     该组原来有几条（含代表行）；1 表示没有重复
     * @param otherCities    同 {@code source+title+company} 但**不同 city** 的行数
     * @param otherCityCount 同 {@code source+title+company} 但**不同 city** 的城市数
     *                       （前端文案「另有 N 个城市也在招」用这个，不是 {@code otherCities} ——
     *                       2 个城市可能有 5 条岗位，说"5 个城市"是错的）
     * @param sameCityOthers 同城的其它行（用于展开），保持其出现顺序
     */
    public record Group(Job representative,
                        int groupCount,
                        int otherCities,
                        int otherCityCount,
                        List<Job> sameCityOthers) {

        /** 是否发生了同城合并（前端据此决定要不要渲染"同城还有 N 条"）。 */
        public boolean merged() {
            return groupCount > 1;
        }
    }
}

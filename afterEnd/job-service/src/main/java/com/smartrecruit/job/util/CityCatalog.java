package com.smartrecruit.job.util;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 城市名常量表：用来判断 {@code job.city} 的「城市+下级地区」拼值属于哪座城市。
 *
 * <h3>为什么必须有一张表，而不是继续用正则</h3>
 *
 * <p>{@code job.city} 存的是<b>没有分隔符</b>的拼值（{@code JobIngestServiceImpl#buildCity}
 * 把 BOSS 的 {@code city} 与 {@code district} 直接相接），例如：
 * <pre>
 *   广州天河区     郑州管城回族区     东莞南城街道     长沙县     东莞
 * </pre>
 *
 * <p>T17 起用一条两段式正则（{@code ^(.{2,4}?)[^区县市]{2,3}[区县市]$}）来"拆"。
 * 那条正则的本质是<b>猜</b>：它按字符个数试探城市边界，遇上中国城市的命名不规则
 * 就会切错。实测（T71，320 行存量数据）三类走不通的值：
 * <pre>
 *   郑州管城回族区  →  切出 "郑州管"      （惰性量词在 3 字处收手）
 *   驻马店驿城区    →  切出 "驻马"        （城市是 3 字，正则只敢试 2~4 字的"惰性最短"）
 *   黔东南丹寨县    →  切出 "黔东"        （同上）
 * </pre>
 * 这三条是<b>确定的错误</b>（不是"可能不准"）：筛选项里摆着「郑州管」这种半个词，
 * 用户既不知道它指哪，点下去还查不到东西。
 *
 * <p>正则还可能把<b>无行政后缀</b>的区名整个吞掉：{@code 青岛城阳}、{@code 无锡新吴}、
 * {@code 上海长宁}、{@code 北京通州}（数据里真有这些写法）没有"区/县/市"结尾，
 * 老正则的 {@code [区县市]$} 匹配不上，于是原样输出 —— 一级城市里混进了一批区名。
 *
 * <p>所以本类改用<b>白名单</b>：只有"是某座已知城市名开头"才算这座城市。
 * 白名单认不出城市名，但名单是我们自己维护的、可枚举的、可复核的；
 * 字符个数猜出来的边界则没有任何依据。
 *
 * <h3>本类只回答一个问题</h3>
 *
 * <p>"这个 {@code job.city} 原值属于哪座城市"。<b>不做切分、不产出"下级地区"片段</b> ——
 * 因为筛选用的是 {@code job.city} 的原值前缀（{@code city LIKE '东莞南城街道%'}），
 * 而原值调用方本来就有，多算一个"片段"只会多一个可能和原值不一致的中间量
 * （实测踩过：把 {@code 长沙县} 切成「长沙」+「县」，前端拿"县"去匹配一条都查不到）。
 *
 * <h3>约束（改动本表前必读）</h3>
 *
 * <p><b>表中任意两个城市名不得互为前缀。</b>匹配是"取长度最长的那个前缀"，
 * 若表中同时存在 {@code A} 与 {@code A+B}，{@code "A+B…"} 会被判给较长的那个，
 * 结果不稳定。当前表里没有这种组合（已由 {@code static} 块自检，见下）。
 *
 * <p>本类<b>不引任何依赖</b>、<b>不碰数据库</b>、<b>不改表结构</b> —— 就是一张
 * 写死在代码里的字符串表，与 {@code EmployerTypeConstants} / {@code CredibilityConstants}
 * 同一性质。
 *
 * <h3>不认识的 city 怎么办</h3>
 *
 * <p>兜底是<b>整串当成"城市"</b>，并且 {@link #split} 不抛异常、不丢数据。
 * 宁可让一个新城市的岗位以原始粒度出现在一级筛选里（用户仍能筛到它们），
 * 也不能因为"表里没有"就让这些岗位从筛选体系里消失 —— 丢数据的代价远大于多一个标签。
 * 补录方式是往 {@link #CITIES} 里加一行，不需要改任何其它代码。
 */
public final class CityCatalog {

    private CityCatalog() {
    }

    /**
     * 城市白名单。
     *
     * <p>当前 40 条来自 <b>320 行存量数据的实测去重</b>（T72，{@code SELECT DISTINCT city}）：
     * 苏州、长沙、广州、武汉、济南、西安、郑州、北京、重庆、东莞、成都、天津、南京、杭州、
     * 深圳、上海、临沂、唐山、大连、威海、宁波、宿州、德州、抚顺、无锡、昆明、沈阳、济宁、
     * 海口、淄博、滨州、烟台、肇庆、遵义、邯郸、镇江、长春、青岛、驻马店、黔东南。
     *
     * <p><b>T73 §C 精简：已删掉原先补的 20 个"库里暂无数据、预置给将来"的城市</b>
     * （佛山、合肥、福州、厦门、南昌、太原、石家庄、贵阳、南宁、兰州、哈尔滨、
     * 乌鲁木齐、呼和浩特、温州、嘉兴、泉州、潍坊、南通、常州、徐州）。
     *
     * <p>为什么删：本表的每一条都应该是<b>能在库里指出来的一条实测数据</b>。
     * 混进 20 条"我猜将来会采到"的城市之后，这张表就从"事实清单"退化成"事实 + 猜测"，
     * 复核时无法逐条对齐，答辩被问"这些城市的数据呢"也答不上来。
     * 而删掉它们<b>不损失任何现有功能</b>（那 20 个城市今天在库里一条数据都没有，
     * 一级筛选列表本来就不含它们）。
     *
     * <p>代价（如实写）：将来真采到"佛山顺德区"这类新城市时，因为表里没有"佛山"，
     * 会被兜底成"整串当一级城市"（见 {@link #split}）—— 岗位<b>不会丢</b>，
     * 但那一行会以 {@code 佛山顺德区} 的原始粒度出现在一级列表里，并在日志里打一条 warn。
     * 补录方式仍然是往 {@link #CITIES} 里加一行，不需要动任何其它代码。
     */
    private static final List<String> CITIES = List.of(
            // —— 存量数据里出现的 40 个（T72/T73 用 SELECT DISTINCT city 逐条核对过）——
            "北京", "上海", "天津", "重庆",
            "广州", "深圳", "东莞", "成都", "杭州", "南京", "武汉", "西安",
            "苏州", "长沙", "郑州", "济南", "青岛", "无锡", "宁波", "大连",
            "沈阳", "长春", "昆明", "海口", "烟台", "威海", "临沂", "唐山",
            "抚顺", "济宁", "淄博", "滨州", "德州", "宿州", "肇庆", "遵义",
            "邯郸", "镇江", "驻马店", "黔东南"
    );

    /**
     * 二级「下级地区」的 <b>同地区多写法归并表</b>（T73 §B）。
     *
     * <h3>它解决什么问题</h3>
     *
     * <p>{@code job.city} 存的是<b>采集端抓下来的原始地点串</b>，同一个地区因此出现过两种写法：
     * <pre>
     *   广州番禺    /  广州番禺区
     *   郑州管城    /  郑州管城回族区
     * </pre>
     * 不归并时二级列表里会并排出现两个标签，用户不知道该点哪个；
     * 而其中"没带后缀"的那个（如 {@code 广州番禺}）往往只有零星几条。
     *
     * <h3>取哪个当规范名</h3>
     *
     * <p><b>带行政后缀的完整正式名</b>（用户口径：「按广州番禺区这种」）。
     * 民族区/自治县的<b>全称</b>优先：{@code 郑州管城} → {@code 郑州管城回族区}。
     *
     * <h3>为什么 key 是"短名"而不是"规范名"</h3>
     *
     * <p>因为筛选 SQL 是前缀匹配（{@code city LIKE '<key>%'}）：
     * 短名 {@code 广州番禺} 是规范名 {@code 广州番禺区} 的前缀，
     * 所以一条 {@code LIKE '广州番禺%'} 就能<b>同时命中两种原值</b>
     * （以及将来可能出现的 {@code 广州番禺市桥…} 这类更深粒度）。
     * 反过来拿规范名当前缀会漏掉短名那条 —— 这正是本单要修的"只改标签、筛不到数据"。
     *
     * <p>换句话说：<b>展示名</b>取长的那条（完整正式名），<b>匹配键</b>取短的那条（前缀能力更强），
     * 两者分工不同，见 {@link #canonicalDistrict} 与 {@link #districtPrefix}。
     *
     * <h3>约束（改本表前必读）</h3>
     *
     * <p>三条自检写在 {@code static} 块里（不满足直接启动失败，不留到线上）：
     * <ol>
     *   <li>任一短名不得是另一短名的前缀（否则"最长前缀优先"判定不稳定）；</li>
     *   <li>每个短名必须以 {@link #CITIES} 里某个城市名开头（否则它会被判给兜底城市）；</li>
     *   <li>规范名必须以对应的短名开头（否则 {@code LIKE 短名%} 覆盖不到规范名，归并等于白做）。</li>
     * </ol>
     *
     * <p><b>不改表结构</b>：本表只在查询/常量层做归并，{@code job.city} 一个字节没动。
     * 原始值仍可复盘，采集端下次写入也不会被覆盖。
     *
     * <p>这 10 组不是猜的：由 320 行存量数据的 {@code SELECT DISTINCT city} 自动探测得出
     * （判据：B == A + 一个行政后缀），探测脚本与逐条清单见 T73 交付报告 §B。
     */
    private static final Map<String, String> DISTRICT_ALIASES = Map.ofEntries(
            Map.entry("北京朝阳", "北京朝阳区"),
            Map.entry("北京通州", "北京通州区"),
            Map.entry("天津东丽", "天津东丽区"),
            Map.entry("广州番禺", "广州番禺区"),
            Map.entry("广州黄埔", "广州黄埔区"),
            Map.entry("杭州滨江", "杭州滨江区"),
            Map.entry("杭州萧山", "杭州萧山区"),
            Map.entry("深圳宝安", "深圳宝安区"),
            Map.entry("西安未央", "西安未央区"),
            Map.entry("郑州管城", "郑州管城回族区")
    );

    /** 归并短名按长度倒序（与 {@link #BY_LENGTH_DESC} 同理，保证最长前缀优先）。 */
    private static final List<String> ALIAS_KEYS_DESC;

    /** 按长度倒序的城市表：保证「驻马店」先于「驻」被尝试（表里没有「驻」这种单字，但规则如此）。 */
    private static final List<String> BY_LENGTH_DESC;

    static {
        List<String> sorted = new ArrayList<>(new LinkedHashSet<>(CITIES));
        sorted.sort(Comparator.comparingInt(String::length).reversed());
        BY_LENGTH_DESC = List.copyOf(sorted);

        // 自检：任意两个城市名不得互为前缀，否则"最长前缀优先"的判定会不稳定。
        // 这是开发期就该暴露的问题（多打一个字的手误），所以在类初始化时直接失败，
        // 而不是让它在线上表现为"某个城市的岗位被算到另一个城市名下"。
        for (String a : BY_LENGTH_DESC) {
            for (String b : BY_LENGTH_DESC) {
                if (!a.equals(b) && a.startsWith(b)) {
                    throw new IllegalStateException(
                            "CityCatalog 常量表自检失败：\"" + b + "\" 是 \"" + a + "\" 的前缀，"
                                    + "匹配结果将不稳定。请改名或合并这两条。");
                }
            }
        }

        List<String> aliasKeys = new ArrayList<>(DISTRICT_ALIASES.keySet());
        aliasKeys.sort(Comparator.comparingInt(String::length).reversed());
        ALIAS_KEYS_DESC = List.copyOf(aliasKeys);

        for (String key : ALIAS_KEYS_DESC) {
            String canonical = DISTRICT_ALIASES.get(key);
            // ① 短名之间不得互为前缀（否则"取最长短名"的结果取决于表的顺序）
            for (String other : ALIAS_KEYS_DESC) {
                if (!key.equals(other) && key.startsWith(other)) {
                    throw new IllegalStateException(
                            "CityCatalog 归并表自检失败：短名 \"" + other + "\" 是 \"" + key + "\" 的前缀，"
                                    + "归并归属将不稳定。请合并这两组。");
                }
            }
            // ② 短名必须以某个已知城市名开头，否则它根本不会被 CityCatalog.split 判到那座城市
            boolean underKnownCity = BY_LENGTH_DESC.stream().anyMatch(key::startsWith);
            if (!underKnownCity) {
                throw new IllegalStateException(
                        "CityCatalog 归并表自检失败：短名 \"" + key + "\" 不属于 CITIES 里任何一座城市，"
                                + "这条归并永远不会被触发（先确认城市名有没有写错）。");
            }
            // ③ 规范名必须以短名开头 —— 否则 districtPrefix 给出的 LIKE 前缀覆盖不到规范名，
            //    会出现"标签显示了、点下去筛不到"的假归并。
            if (!canonical.startsWith(key)) {
                throw new IllegalStateException(
                        "CityCatalog 归并表自检失败：规范名 \"" + canonical + "\" 不以短名 \"" + key
                                + "\" 开头，前缀匹配覆盖不到它，归并将只改标签不改数据。");
            }
        }
    }

    /**
     * 归属判定的结果。
     *
     * @param city    判定出的一级城市名（例：{@code 郑州}）。
     * @param matched 是否由白名单命中。{@code false} 表示这是一条<b>兜底</b>结果
     *                —— 表里没有这座城市的名字，调用方按"整串当城市"处理并建议补表。
     */
    public record Split(String city, boolean matched) {
    }

    /**
     * 判断一个 {@code job.city} 原值属于哪座城市。
     *
     * <p>规则只有一条：<b>取能匹配上的、最长的城市名前缀</b>当一级城市。
     * 没有正则、没有字符个数猜测、不产出下级地区片段（理由见类注释）。
     *
     * <p>调用方拿到 {@code city} 后，与入参 {@code rawCity} 比较即可判断
     * "这条岗位是否细到了下级地区"：{@code !rawCity.equals(city)} 说明原值带了地区后缀。
     *
     * @param rawCity {@code job.city} 原值，可为 null / 空白
     * @return 判定结果；{@code rawCity} 为空时返回 {@code null}（调用方跳过这一行）
     */
    public static Split split(String rawCity) {
        if (rawCity == null) {
            return null;
        }
        String value = rawCity.trim();
        if (value.isEmpty()) {
            return null;
        }

        for (String city : BY_LENGTH_DESC) {
            if (value.startsWith(city)) {
                return new Split(city, true);
            }
        }

        // 兜底：不认识的城市 ⇒ 整串当一级。
        // 不抛异常、不跳过：新城市的岗位必须还能被筛到（理由见类注释）。
        return new Split(value, false);
    }

    /**
     * 把一个二级地区的<b>任一写法</b>，归一到<b>规范名</b>（用于展示与回传）。
     *
     * <p>命中 {@link #DISTRICT_ALIASES} 的短名前缀时返回该组的规范名（完整正式名），
     * 否则<b>原样返回</b> —— 没登记的地区一个字节都不改。
     *
     * <p>例：{@code 广州番禺 → 广州番禺区}、{@code 郑州管城 → 郑州管城回族区}、
     * {@code 东莞南城街道 → 东莞南城街道}（未登记，原样）。
     *
     * <p>两侧写法都接受：{@code 广州番禺} 与 {@code 广州番禺区} 都返回 {@code 广州番禺区}，
     * 所以就算前端（或缓存、或书签）回传的是旧写法，接口也不会因此多出一个地区。
     */
    public static String canonicalDistrict(String rawDistrict) {
        if (rawDistrict == null) {
            return null;
        }
        String value = rawDistrict.trim();
        if (value.isEmpty()) {
            return rawDistrict;
        }
        for (String key : ALIAS_KEYS_DESC) {
            if (value.startsWith(key)) {
                return DISTRICT_ALIASES.get(key);
            }
        }
        return rawDistrict;
    }

    /**
     * 把二级地区的<b>任一写法</b>换算成筛选 SQL 要用的<b>前缀键</b>。
     *
     * <p>登记过的地区返回它的<b>短名</b>（{@code 广州番禺区 → 广州番禺}），
     * 这样一条 {@code city LIKE '广州番禺%'} 能同时命中 {@code 广州番禺} 与
     * {@code 广州番禺区} 两种原值；未登记的地区原样返回（行为与本单之前完全一致）。
     *
     * <p>与 {@link #canonicalDistrict} 的分工：那个管"显示成什么"，这个管"查什么"。
     * 两个都不做时会出现本单要修的两种病之一 ——
     * 只做 former：标签合并了但点下去只查到一半数据（筛不到另一种写法）；
     * 只做 latter：数据都能查到，但列表里同一个地区摆着两个标签。
     */
    public static String districtPrefix(String district) {
        if (district == null) {
            return null;
        }
        String value = district.trim();
        if (value.isEmpty()) {
            return district;
        }
        for (String key : ALIAS_KEYS_DESC) {
            if (value.startsWith(key)) {
                return key;
            }
        }
        return district;
    }
}

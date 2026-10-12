package com.smartrecruit.job.util;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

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
     * <p>又补了 20 个<b>目前库里没有、但国内招聘数据里常见</b>的城市（佛山、合肥、福州、
     * 厦门、南昌、太原、石家庄、贵阳、南宁、兰州、哈尔滨、乌鲁木齐、呼和浩特、温州、
     * 嘉兴、泉州、潍坊、南通、常州、徐州）：表是给"以后采到的数据"用的，
     * 只在今天有数据时才认城市，等于每采一个新城市就要改一次代码 + 发一次版。
     * 补的这 20 个彼此之间、以及与原有 40 个之间都<b>不互为前缀</b>（已自检）。
     */
    private static final List<String> CITIES = List.of(
            // —— 存量数据里出现的 40 个 ——
            "北京", "上海", "天津", "重庆",
            "广州", "深圳", "东莞", "成都", "杭州", "南京", "武汉", "西安",
            "苏州", "长沙", "郑州", "济南", "青岛", "无锡", "宁波", "大连",
            "沈阳", "长春", "昆明", "海口", "烟台", "威海", "临沂", "唐山",
            "抚顺", "济宁", "淄博", "滨州", "德州", "宿州", "肇庆", "遵义",
            "邯郸", "镇江", "驻马店", "黔东南",
            // —— 预置：目前库里没有、后续采集大概率会遇到的常见城市 ——
            "佛山", "合肥", "福州", "厦门", "南昌", "太原", "石家庄", "贵阳",
            "南宁", "兰州", "哈尔滨", "乌鲁木齐", "呼和浩特", "温州", "嘉兴",
            "泉州", "潍坊", "南通", "常州", "徐州"
    );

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
}

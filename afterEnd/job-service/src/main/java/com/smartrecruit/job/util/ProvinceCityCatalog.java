package com.smartrecruit.job.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.dto.ProvinceOption;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T191：省级行政区 → 城市的内存映射表，以及「三级联选」需要的两个判定。
 *
 * <h3>为什么单独一张表，不复用 {@link CityCatalog}</h3>
 *
 * <p>{@code CityCatalog} 是 T72/T73 建的城市白名单，只有 40 条，且 T73 §C 刻意删掉了
 * 「库里暂无数据、预置给将来」的 20 个城市。而本单要回答的是<b>另一个问题</b>：
 * 「这条 {@code job.city} 属于哪个<b>省</b>」。实测全表 290 个 distinct city 值里，
 * 有 60 座城市的身影（佛山、合肥、南通、厦门、呼和浩特、黔东南…），
 * 其中约 20 座不在 {@code CityCatalog} 白名单里 —— 它们现在是被
 * {@code CityCatalog.split} 兜底成「整串当城市」的。
 *
 * <p>所以这里建一张独立的 34 省 → 60 城映射，只做归属判定，不改 {@code CityCatalog}
 * 一个字节（一级筛选项 {@code city} / 二级 {@code districtsByCity} 保持原样）。
 *
 * <h3>为什么是内存映射，不给 job 表加列</h3>
 *
 * <p>工单边界明确：不改表结构、不做 2000 行 UPDATE。{@code job.city} 是自由文本
 * （{@code 长沙岳麓区 / 长沙 / 广州天河区 / 广州天河 / 长沙县} 五种写法并存），
 * 加 {@code province} 列就得先解决「这一行到底属于哪个省」的解析问题 —— 解析完还得
 * 回写全表，等于把同一份事实存两遍，采集端下次写入又会把新值冲掉。
 * 映射放在代码里、由单测对着 DB 的 distinct 快照逐条压，是唯一可复核的做法。
 *
 * <h3>表里为什么只放「库里真有数据」的城市</h3>
 *
 * <p>沿用 T73 §C 的纪律：每一条都应该是能在库里指出来的一条实测数据。
 * 34 个省级行政区一个不少（前端第一行要摆满 34 个），但没采到岗位的省
 * {@code cities} 给空数组 —— 前端提示「暂无在招岗位」，而不是让用户点一个
 * 必然 0 结果的城市还以为筛选坏了。<b>不预置猜测的城市名。</b>
 *
 * <h3>约束（改 JSON 前必读）</h3>
 *
 * <p>类初始化时直接自检，不满足就启动失败，不留到线上：
 * <ol>
 *   <li>恰好 34 个省级行政区，名称不重复；</li>
 *   <li>同一座城市只能属于一个省；</li>
 *   <li><b>任意两个城市名不得互为前缀</b> —— 归属判定取「最长匹配前缀」，
 *       若表里同时有 {@code A} 与 {@code A+B}，结果会不稳定（与 {@code CityCatalog}
 *       同一条约束，理由见它的类注释）；</li>
 *   <li>城市名不得为空。</li>
 * </ol>
 *
 * <p><b>不碰数据库、不改表结构、不引新依赖</b>（Jackson 项目里已有）。
 */
public final class ProvinceCityCatalog {

    private static final String RESOURCE = "/province-city.json";
    private static final int EXPECTED_PROVINCES = 34;

    /** 34 个省级行政区，顺序即 JSON 里的顺序（标准行政区划顺序），前端据此渲染。 */
    private static final List<ProvinceOption> PROVINCES;
    /** 省名 → 城市列表（不可变）。 */
    private static final Map<String, List<String>> PROVINCE_CITIES;
    /** 城市名 → 省名。 */
    private static final Map<String, String> CITY_TO_PROVINCE;
    /** 城市名按长度倒序，保证「最长前缀优先」。 */
    private static final List<String> CITIES_DESC;

    static {
        try (InputStream in = ProvinceCityCatalog.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("找不到资源文件 " + RESOURCE);
            }
            JsonNode root = new ObjectMapper().readTree(in);
            if (root == null || !root.isArray()) {
                throw new IllegalStateException(RESOURCE + " 顶层必须是数组");
            }

            List<ProvinceOption> provinces = new ArrayList<>();
            Map<String, List<String>> byName = new LinkedHashMap<>();
            Map<String, String> cityToProvince = new LinkedHashMap<>();
            Set<String> seenCities = new LinkedHashSet<>();

            for (JsonNode node : root) {
                String name = node.path("name").asText("").trim();
                if (name.isEmpty()) {
                    throw new IllegalStateException(RESOURCE + " 里有省名为空的条目");
                }
                if (byName.containsKey(name)) {
                    throw new IllegalStateException(RESOURCE + " 省名重复：" + name);
                }
                List<String> cities = new ArrayList<>();
                for (JsonNode c : node.path("cities")) {
                    String city = c.asText("").trim();
                    if (city.isEmpty()) {
                        throw new IllegalStateException(RESOURCE + " 里 " + name + " 含空城市名");
                    }
                    if (!seenCities.add(city)) {
                        throw new IllegalStateException(RESOURCE + " 城市重复归属：" + city
                                + "（已属于 " + cityToProvince.get(city) + "，又出现在 " + name + "）");
                    }
                    cities.add(city);
                    cityToProvince.put(city, name);
                }
                provinces.add(new ProvinceOption(name, List.copyOf(cities)));
                byName.put(name, List.copyOf(cities));
            }

            if (provinces.size() != EXPECTED_PROVINCES) {
                throw new IllegalStateException(RESOURCE + " 应有 " + EXPECTED_PROVINCES
                        + " 个省级行政区，实际 " + provinces.size() + " 个");
            }

            List<String> desc = new ArrayList<>(seenCities);
            desc.sort(Comparator.comparingInt(String::length).reversed());
            for (String a : desc) {
                for (String b : desc) {
                    if (!a.equals(b) && a.startsWith(b)) {
                        throw new IllegalStateException(RESOURCE + " 自检失败：\"" + b + "\" 是 \""
                                + a + "\" 的前缀，最长前缀归属判定将不稳定");
                    }
                }
            }

            PROVINCES = List.copyOf(provinces);
            PROVINCE_CITIES = Map.copyOf(byName);
            CITY_TO_PROVINCE = Map.copyOf(cityToProvince);
            CITIES_DESC = List.copyOf(desc);
        } catch (Exception e) {
            throw new IllegalStateException("ProvinceCityCatalog 初始化失败：" + e.getMessage(), e);
        }
    }

    private ProvinceCityCatalog() {
    }

    /** 34 个省级行政区（不可变，顺序稳定）。供 filter-options 的 {@code provinces} 直接返回。 */
    public static List<ProvinceOption> provinces() {
        return PROVINCES;
    }

    /**
     * 该省的城市列表；省名不存在时返回 {@code null}（调用方据此拒绝未知省份，
     * 而不是静默展开成空集合 —— 那会让「筛了个不存在的省」返回全量岗位）。
     */
    public static List<String> citiesOf(String provinceName) {
        if (provinceName == null) {
            return null;
        }
        return PROVINCE_CITIES.get(provinceName.trim());
    }

    /** 是否是 34 个省级行政区之一。 */
    public static boolean isKnownProvince(String provinceName) {
        return provinceName != null && PROVINCE_CITIES.containsKey(provinceName.trim());
    }

    /**
     * 判断一个 {@code job.city} 原值属于哪个省。
     *
     * <p>规则只有一条：<b>取能匹配上的、最长的城市名前缀</b>，再查它归属的省。
     * 不猜字符个数、不切分、不改原值。
     *
     * <p>例：{@code 广州天河区 → 广东省}、{@code 长沙县 → 湖南省}、
     * {@code 呼和浩特新城 → 内蒙古自治区}、{@code 黔东南丹寨县 → 贵州省}。
     *
     * @return 省名；认不出来返回 {@code null}（<b>不做「未知」兜底</b> ——
     *         单测会拿 DB 的 distinct 快照逐条断言 0 个 null，映射漏了就测试失败）
     */
    public static String provinceOf(String rawCity) {
        if (rawCity == null) {
            return null;
        }
        String value = rawCity.trim();
        if (value.isEmpty()) {
            return null;
        }
        for (String city : CITIES_DESC) {
            if (value.startsWith(city)) {
                return CITY_TO_PROVINCE.get(city);
            }
        }
        return null;
    }

    /**
     * 命中的城市名（{@link #provinceOf} 的中间结果），供诊断/单测用。
     * 认不出来返回 {@code null}。
     */
    public static String cityOf(String rawCity) {
        if (rawCity == null) {
            return null;
        }
        String value = rawCity.trim();
        if (value.isEmpty()) {
            return null;
        }
        for (String city : CITIES_DESC) {
            if (value.startsWith(city)) {
                return city;
            }
        }
        return null;
    }

    /**
     * T191：二级地区 → 筛选 SQL 用的<b>前缀键</b>，在 T73 §B 的别名归并之上
     * 再加一层「去掉 区/县/市 后缀也能匹配」的容错。
     *
     * <h3>要解决什么</h3>
     *
     * <p>{@code job.city} 里同一个地区常有两种写法，例如
     * {@code 广州天河区 50 条 / 广州天河 47 条}、{@code 广州黄埔区 32 / 广州黄埔 34}。
     * 用户点的是带后缀的标签，若直接 {@code LIKE '广州天河区%'} 就漏掉短名那 47 条。
     * 把后缀去掉得到 {@code 广州天河}，一条 {@code LIKE '广州天河%'} 同时命中两种原值。
     *
     * <h3>★ 为什么不能无条件去后缀（本方法最关键的一行）</h3>
     *
     * <p>{@code 长沙县} 去掉「县」是 {@code 长沙} —— 那已经是<b>城市名</b>，
     * {@code LIKE '长沙%'} 会把整个长沙（含 长沙岳麓区 98、长沙 72…）一起捞进来，
     * 「选长沙县」的 total 从 24 条虚涨到几百条，省份/城市对账当场穿帮。
     * 同理 {@code 德州禹城市} 去掉「市」是 {@code 德州禹城}（不是城市名，安全），
     * 但 {@code 邯郸武安市} 去掉「市」是 {@code 邯郸武安}（也不是城市名，安全）。
     *
     * <p>所以加一道闸：<b>去掉后缀后的串若恰好是某个已知城市名，就不去</b>，
     * 保留原值做精确前缀。其余情况用更短的那个前缀（它是原值的前缀，天然覆盖原值本身）。
     *
     * <h3>与 {@link CityCatalog#districtPrefix} 的关系</h3>
     *
     * <p>先走 {@code CityCatalog.districtPrefix}（T73 §B 的 10 组多写法归并，
     * 例如 {@code 郑州管城回族区 → 郑州管城}、{@code 广州番禺区 → 广州番禺}），
     * 再叠这一层通用去后缀。对<b>没有行政后缀</b>的 district（如
     * {@code 东莞南城街道}、{@code 成都高新区}）返回值与改前逐字相同，
     * 因此旧调用方在这类值上的行为完全不变。
     */
    public static String districtPrefix(String district) {
        if (district == null) {
            return null;
        }
        String value = district.trim();
        if (value.isEmpty()) {
            return district;
        }

        String base = CityCatalog.districtPrefix(value);
        String stripped = stripAdminSuffix(base);
        if (stripped == null || stripped.equals(base)) {
            return base;
        }
        // 去完后缀退化成纯城市名 ⇒ 不去，否则前缀会扩大到整座城市。
        // ⚠️ 判定必须查「本表的 60 城」，不能用 CityCatalog.split 的兜底结果：
        // 那张白名单只有 40 城，对「佛山顺德」这类不在表里的串会兜底成「整串当城市」，
        // 于是 stripped.equals(split.city()) 恒为 true，去后缀对所有非白名单城市全部失效。
        if (CITY_TO_PROVINCE.containsKey(stripped)) {
            return base;
        }
        return stripped;
    }

    /** 去掉末尾一个 区/县/市；太短（&lt;3 字）或没有后缀时返回 null。 */
    private static String stripAdminSuffix(String value) {
        if (value == null || value.length() < 3) {
            return null;
        }
        char last = value.charAt(value.length() - 1);
        if (last == '区' || last == '县' || last == '市') {
            return value.substring(0, value.length() - 1);
        }
        return null;
    }
}

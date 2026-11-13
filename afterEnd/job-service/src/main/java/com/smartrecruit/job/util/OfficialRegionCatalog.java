package com.smartrecruit.job.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T192：官方行政区划（34 省 → 全量地级行政区 → 官方区县）+ 290 个 DB 原值的逐条归属。
 *
 * <h3>与 {@link ProvinceCityCatalog} 的分工</h3>
 *
 * <p>T191 那张表只回答「属于哪个省 / 哪个城市」，并且只收库里真有岗位的 60 城；
 * 本表回答的是<b>显示层</b>的三级问题：这条原值该显示成哪个官方市、哪个官方区县。
 * 两张表不改彼此：省份筛选 SQL 仍走 {@code ProvinceCityCatalog.citiesOf} 展开前缀 OR，
 * 前端官方标签仍走这里的 {@code rawMapping}。验收脚本已对 290 个原值做过双向一致性
 * 核对，<b>省 / 市归属零分歧</b>，所以「页面显示 555」与「点广东省查到 555」是同一个口径。
 *
 * <h3>为什么映射是数据而不是 Java 里的解析规则</h3>
 *
 * <p>{@code E:/ds/_t192/gen_regions.py} 生成 {@code official-regions.json} 时，
 * 已经用同一套规则把 290 个原值逐条跑过一遍，并把结果写成 {@code rawMapping}。
 * 前端 {@code officialRegions.js} 读同源的 {@code officialRegions.data.js}，
 * 后端这里读 {@code rawMapping} —— 只维护一份规则、一份事实，避免两套解析器漂移。
 * 生成脚本另有自检：认不出城市的原值直接生成失败，不许带「未知」上线。
 *
 * <h3>新原值怎么办（不许静默丢弃）</h3>
 *
 * <p>采集端以后写入没见过的 {@code job.city} 时，{@code rawMapping} 里查不到。
 * 此时退回 {@code ProvinceCityCatalog.cityOf/provinceOf} 的最长前缀（落到最近地级市，
 * 区县留空），并在 {@code filterOptions()} 打 warn 列出清单；若连城市都认不出，
 * {@link #unmapped(Collection)} 会把它列出来，同样是 warn 而不是悄悄少一批岗位。
 * 计数（{@code regionCounts}）始终原样返回，<b>映射失败绝不影响岗位数</b>。
 *
 * <p><b>不引新依赖</b>（Jackson 项目里已有）、不碰数据库、不改查询逻辑。
 */
public final class OfficialRegionCatalog {

    private static final String RESOURCE = "/official-regions.json";

    /** 原值 → 官方三级归属（不可变）。 */
    private static final Map<String, Region> RAW_MAPPING;
    /** "省|市" → 官方区县清单（不可变）。 */
    private static final Map<String, List<String>> DISTRICTS;

    static {
        try (InputStream in = OfficialRegionCatalog.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("找不到资源文件 " + RESOURCE);
            }
            JsonNode root = new ObjectMapper().readTree(in);
            if (root == null || !root.isObject() || !root.path("rawMapping").isObject()) {
                throw new IllegalStateException(RESOURCE + " 顶层必须含 rawMapping 对象");
            }

            Map<String, Region> mapping = new LinkedHashMap<>();
            root.path("rawMapping").fields().forEachRemaining(entry -> {
                JsonNode v = entry.getValue();
                mapping.put(entry.getKey(), new Region(
                        v.path("province").asText(""),
                        v.path("city").asText(""),
                        v.path("district").asText(""),
                        v.path("reason").asText("")));
            });
            if (mapping.isEmpty()) {
                throw new IllegalStateException(RESOURCE + " rawMapping 不能为空");
            }

            Map<String, List<String>> districts = new LinkedHashMap<>();
            for (JsonNode p : root.path("provinces")) {
                String province = p.path("name").asText("");
                for (JsonNode c : p.path("cities")) {
                    List<String> list = new ArrayList<>();
                    c.path("districts").forEach(d -> list.add(d.asText("")));
                    districts.put(province + "|" + c.path("name").asText(""), List.copyOf(list));
                }
            }

            RAW_MAPPING = Collections.unmodifiableMap(mapping);
            DISTRICTS = Collections.unmodifiableMap(districts);
        } catch (Exception e) {
            throw new IllegalStateException("OfficialRegionCatalog 初始化失败：" + e.getMessage(), e);
        }
    }

    private OfficialRegionCatalog() {
    }

    /** 一个 {@code job.city} 原值的官方三级归属。 */
    public static final class Region {
        private final String province;
        private final String city;
        private final String district;
        private final String reason;

        Region(String province, String city, String district, String reason) {
            this.province = province;
            this.city = city;
            this.district = district;
            this.reason = reason;
        }

        public String getProvince() {
            return province;
        }

        public String getCity() {
            return city;
        }

        /** 官方区县名；空串表示这条只到市级（纯城市名 / 功能区 / 未收录写法）。 */
        public String getDistrict() {
            return district;
        }

        public String getReason() {
            return reason;
        }
    }

    /**
     * 解析原值。表里有就直接返回；没有则退回 T191 的最长前缀落到最近地级市。
     * <b>只有连城市都认不出时 province/city 才为空</b>，并由 {@link #unmapped} 暴露。
     */
    public static Region resolve(String rawCity) {
        String key = rawCity == null ? "" : rawCity.trim();
        Region hit = RAW_MAPPING.get(key);
        if (hit != null) {
            return hit;
        }
        String province = ProvinceCityCatalog.provinceOf(key);
        String city = ProvinceCityCatalog.cityOf(key);
        if (province != null && city != null) {
            return new Region(province, city, "", "catalog-fallback");
        }
        return new Region("", "", "", "unknown");
    }

    /** 官方区县清单；省/市没收录时返回空列表。 */
    public static List<String> officialDistricts(String province, String city) {
        return DISTRICTS.getOrDefault(province + "|" + city, List.of());
    }

    /** 逐条检查，返回完全无法归到「省 + 地级市」的原值清单（供 warn，不许静默丢弃）。 */
    public static List<String> unmapped(Collection<String> rawCities) {
        List<String> result = new ArrayList<>();
        if (rawCities == null) {
            return result;
        }
        for (String raw : rawCities) {
            Region r = resolve(raw);
            if (r.getProvince().isEmpty() || r.getCity().isEmpty()) {
                result.add(raw);
            }
        }
        return result;
    }

    /** 表规模，供单测与诊断打印。 */
    public static int mappingSize() {
        return RAW_MAPPING.size();
    }

    /** 地级行政区总数，供单测与诊断打印。 */
    public static int prefectureSize() {
        return DISTRICTS.size();
    }
}

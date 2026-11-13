package com.smartrecruit.job.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T192 官方三级区划映射单测。
 *
 * <p>样本 {@code city-samples-t191.txt} 是真库导出的 290 个 distinct {@code job.city}
 * 原值（T191 同一份快照：289 个 status=1 + 1 个仅 status=0 的「合肥庐阳区」）。
 * 生成期脚本 {@code E:/ds/_t192/gen_regions.py} 已把逐条结果写进
 * {@code official-regions.json#rawMapping}，这里逐条复核，<b>0 个未知</b>。
 *
 * <p>不连数据库：快照可复核可复跑；「快照 == 当前库」由验收阶段的 SQL 对账保证。
 */
class OfficialRegionCatalogTest {

    private static final String SAMPLES = "/city-samples-t191.txt";

    private static List<String> samples() throws Exception {
        List<String> lines = new ArrayList<>();
        try (InputStream in = OfficialRegionCatalogTest.class.getResourceAsStream(SAMPLES)) {
            assertNotNull(in, "找不到单测样本 " + SAMPLES);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String v = line.trim();
                    if (!v.isEmpty()) {
                        lines.add(v);
                    }
                }
            }
        }
        return lines;
    }

    @Test
    @DisplayName("① 官方表规模：34 省 / 342 个地级行政区 / 290 条逐值映射")
    void catalogScale() {
        assertEquals(290, OfficialRegionCatalog.mappingSize());
        assertEquals(342, OfficialRegionCatalog.prefectureSize());
        assertEquals(34, ProvinceCityCatalog.provinces().size());
        assertTrue(OfficialRegionCatalog.officialDistricts("广东省", "佛山").contains("顺德区"));
        assertTrue(OfficialRegionCatalog.officialDistricts("广东省", "佛山").contains("南海区"));
        assertTrue(OfficialRegionCatalog.officialDistricts("广东省", "广州").contains("天河区"));
        // 浦东新区是官方行政区，不能被「新区」正则误伤
        assertTrue(OfficialRegionCatalog.officialDistricts("上海市", "上海").contains("浦东新区"));
    }

    @Test
    @DisplayName("② 完备性：290 个原值逐条映射到「省 + 地级市」，0 个未知")
    void everyRawValueMapsToProvinceAndCity() throws Exception {
        List<String> values = samples();
        assertEquals(290, values.size(), "样本应为真库导出的 290 个 distinct city 值");

        List<String> unknown = OfficialRegionCatalog.unmapped(values);
        Map<String, Integer> byReason = new LinkedHashMap<>();
        Map<String, String> mismatchWithT191 = new LinkedHashMap<>();

        for (String raw : values) {
            OfficialRegionCatalog.Region r = OfficialRegionCatalog.resolve(raw);
            byReason.merge(r.getReason(), 1, Integer::sum);

            // 与 T191 省份筛选 SQL 的展开表交叉核对：两边省市归属必须一致，
            // 否则会出现「页面显示 555，点广东省查出 400」这种对不上账的情况。
            String oldProvince = ProvinceCityCatalog.provinceOf(raw);
            String oldCity = ProvinceCityCatalog.cityOf(raw);
            if (!r.getProvince().equals(oldProvince) || !r.getCity().equals(oldCity)) {
                mismatchWithT191.put(raw, r.getProvince() + "/" + r.getCity()
                        + " vs " + oldProvince + "/" + oldCity);
            }
        }

        assertTrue(unknown.isEmpty(),
                "有 " + unknown.size() + " 个原值找不到省 + 地级市（不许留未知兜底）：" + unknown);
        assertTrue(mismatchWithT191.isEmpty(),
                "与 T191 省份白名单归属不一致：" + mismatchWithT191);
        assertEquals(290, byReason.values().stream().mapToInt(Integer::intValue).sum());
        System.out.println("[T192] 290 个原值映射理由分布：" + byReason);
    }

    @Test
    @DisplayName("③ 区县名一律官方短名，非行政功能区归市级")
    void districtNamesAreOfficial() {
        assertRegion("佛山顺德区", "广东省", "佛山", "顺德区");
        assertRegion("佛山南海区", "广东省", "佛山", "南海区");
        assertRegion("广州天河", "广东省", "广州", "天河区");      // 不带「区」字归到同名区县
        assertRegion("广州天河区", "广东省", "广州", "天河区");
        assertRegion("内江市中区", "四川省", "内江", "市中区");
        assertRegion("呼和浩特新城", "内蒙古自治区", "呼和浩特", "新城区");
        assertRegion("哈尔滨南岗", "黑龙江省", "哈尔滨", "南岗区");
        assertRegion("长治潞州区", "山西省", "长治", "潞州区");
        assertRegion("长沙县", "湖南省", "长沙", "长沙县");        // 整串官方名
        assertRegion("黔东南丹寨县", "贵州省", "黔东南", "丹寨县");
        assertRegion("苏州昆山市", "江苏省", "苏州", "昆山市");
        assertRegion("上海浦东", "上海市", "上海", "浦东新区");
        assertRegion("郑州管城", "河南省", "郑州", "管城回族区");
        assertRegion("东莞东城区", "广东省", "东莞", "东城街道");

        // 高新区 / 两江新区不是行政区划：只并到市级计数，不产生区县标签
        assertRegion("合肥高新区", "安徽省", "合肥", "");
        assertRegion("成都高新区", "四川省", "成都", "");
        assertRegion("重庆两江新区", "重庆市", "重庆", "");
        assertRegion("苏州工业园区", "江苏省", "苏州", "");
    }

    @Test
    @DisplayName("④ 新原值不许静默丢弃：表外写法落到最近地级市，真未知才告警")
    void newRawValueIsNeverSilentlyDropped() {
        OfficialRegionCatalog.Region future = OfficialRegionCatalog.resolve("广州未来区");
        assertEquals("广东省", future.getProvince());
        assertEquals("广州", future.getCity());
        assertEquals("", future.getDistrict());
        assertEquals("catalog-fallback", future.getReason());

        assertEquals(List.of("火星基地"), OfficialRegionCatalog.unmapped(List.of("广州未来区", "火星基地")));
        assertFalse(OfficialRegionCatalog.unmapped(List.of("广州天河区", "佛山顺德区")).contains("广州天河区"));
    }

    private static void assertRegion(String raw, String province, String city, String district) {
        OfficialRegionCatalog.Region r = OfficialRegionCatalog.resolve(raw);
        assertEquals(province, r.getProvince(), raw + " 的省");
        assertEquals(city, r.getCity(), raw + " 的地级市");
        assertEquals(district, r.getDistrict(), raw + " 的官方区县");
        if (!district.isEmpty()) {
            assertTrue(OfficialRegionCatalog.officialDistricts(province, city).contains(district),
                    raw + " 映射出的区县必须在官方表里");
        }
    }
}

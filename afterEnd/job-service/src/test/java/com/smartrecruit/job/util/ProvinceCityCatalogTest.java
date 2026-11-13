package com.smartrecruit.job.util;

import com.smartrecruit.job.dto.ProvinceOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T191 省份映射完备性单测。
 *
 * <p><b>核心断言：DB 里出现过的每一个 {@code job.city} 都必须能映射到某个省，0 个未知。</b>
 * 样本 {@code city-samples-t191.txt} 是从真库导出的全表 distinct 快照（290 行）：
 * <pre>
 *   SELECT DISTINCT city FROM job;                       -- 290（含 status=0）
 *   其中 status=1 的 289 个 + 仅 status=0 的「合肥庐阳区」1 个
 * </pre>
 * 生成方式与逐条清单见 T191 交付报告。单测不连数据库 —— 快照让断言可复核、可复跑，
 * 而「快照 == 当前库」这件事在验收阶段用 SQL 重新拉一次对账。
 *
 * <p>不做「未知兜底」：认不出来就返回 null，这里直接让测试失败并打印完整未映射清单，
 * 逼着补 JSON，而不是让那批岗位悄悄从省份筛选里消失。
 */
class ProvinceCityCatalogTest {

    private static final String SAMPLES = "/city-samples-t191.txt";

    private static List<String> samples() throws Exception {
        List<String> lines = new ArrayList<>();
        try (InputStream in = ProvinceCityCatalogTest.class.getResourceAsStream(SAMPLES)) {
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
    @DisplayName("① 34 个省级行政区，名称唯一，且「广东省」确实挂着广州/深圳/东莞")
    void provincesAreComplete() {
        List<ProvinceOption> provinces = ProvinceCityCatalog.provinces();
        assertEquals(34, provinces.size(), "应该是 34 个省级行政区");
        assertEquals(34, provinces.stream().map(ProvinceOption::getName).distinct().count(),
                "省名不得重复");

        List<String> guangdong = ProvinceCityCatalog.citiesOf("广东省");
        assertNotNull(guangdong);
        assertTrue(guangdong.contains("广州"));
        assertTrue(guangdong.contains("深圳"));
        assertTrue(guangdong.contains("东莞"));

        assertNull(ProvinceCityCatalog.citiesOf("不存在的省"),
                "未知省份必须返回 null（调用方据此 400，而不是静默展开成空集合返回全量）");
        assertTrue(ProvinceCityCatalog.isKnownProvince("广东省"));
        // query 参数常带首尾空白，统一 trim 后再查（不是模糊匹配，仍要求全名一致）
        assertTrue(ProvinceCityCatalog.isKnownProvince(" 广东省 "));
        assertFalse(ProvinceCityCatalog.isKnownProvince("广东"));      // 简称不算
    }

    @Test
    @DisplayName("② 完备性：全表 290 个 city 原值全部有省份归属，0 个未知")
    void everyDbCityMapsToAProvince() throws Exception {
        List<String> values = samples();
        assertEquals(290, values.size(), "样本应为真库导出的 290 个 distinct city 值");

        List<String> unknown = new ArrayList<>();
        Map<String, Integer> byProvince = new LinkedHashMap<>();
        Map<String, String> mismatch = new HashMap<>();

        for (String raw : values) {
            String province = ProvinceCityCatalog.provinceOf(raw);
            if (province == null) {
                unknown.add(raw);
                continue;
            }
            byProvince.merge(province, 1, Integer::sum);
            // 反查一致性：命中的城市必须真的挂在这个省下面
            String city = ProvinceCityCatalog.cityOf(raw);
            List<String> cities = ProvinceCityCatalog.citiesOf(province);
            if (city == null || cities == null || !cities.contains(city)) {
                mismatch.put(raw, city + " -> " + province);
            }
        }

        assertTrue(unknown.isEmpty(),
                "有 " + unknown.size() + " 个 city 找不到省份归属（不许留未知兜底）：" + unknown);
        assertTrue(mismatch.isEmpty(), "归属反查不一致：" + mismatch);
        assertEquals(290, byProvince.values().stream().mapToInt(Integer::intValue).sum(),
                "每个样本都必须被计入且只计入一次");
        // 覆盖 24 个有数据的省级行政区（其余 10 个省库里暂无岗位，cities 为空）
        assertEquals(24, byProvince.size(), "实测数据应覆盖 24 个省级行政区");
        System.out.println("[T191] 290 个 city 值省份分布：" + byProvince);
    }

    @Test
    @DisplayName("③ 归属判定用最长城市前缀，易错值逐条钉死")
    void longestCityPrefixWins() {
        assertEquals("湖南省", ProvinceCityCatalog.provinceOf("长沙岳麓区"));
        assertEquals("湖南省", ProvinceCityCatalog.provinceOf("长沙县"));
        assertEquals("广东省", ProvinceCityCatalog.provinceOf("广州天河区"));
        assertEquals("广东省", ProvinceCityCatalog.provinceOf("广州天河"));
        assertEquals("广东省", ProvinceCityCatalog.provinceOf("佛山顺德区"));
        assertEquals("内蒙古自治区", ProvinceCityCatalog.provinceOf("呼和浩特新城"));
        assertEquals("贵州省", ProvinceCityCatalog.provinceOf("黔东南丹寨县"));
        assertEquals("河南省", ProvinceCityCatalog.provinceOf("驻马店驿城区"));
        assertEquals("四川省", ProvinceCityCatalog.provinceOf("内江市中区"));
        assertEquals("江苏省", ProvinceCityCatalog.provinceOf("苏州昆山市"));
        assertEquals("山东省", ProvinceCityCatalog.provinceOf("济南历下区"));
        assertEquals("安徽省", ProvinceCityCatalog.provinceOf("合肥庐阳区"));  // 仅 status=0 的那条
        assertNull(ProvinceCityCatalog.provinceOf("火星基地"));
        assertNull(ProvinceCityCatalog.provinceOf(""));
    }

    @Test
    @DisplayName("④ district 去后缀容错：广州天河区→广州天河，但长沙县不许退化成长沙")
    void districtPrefixTolerance() {
        // 同一地区两种写法：都归到同一个短前缀，一条 LIKE 命中两种原值
        assertEquals("广州天河", ProvinceCityCatalog.districtPrefix("广州天河区"));
        assertEquals("广州天河", ProvinceCityCatalog.districtPrefix("广州天河"));
        assertEquals("广州黄埔", ProvinceCityCatalog.districtPrefix("广州黄埔区"));
        assertEquals("苏州昆山", ProvinceCityCatalog.districtPrefix("苏州昆山市"));

        // ★ 保护：去掉「县」后正好是城市名 ⇒ 保留原值，否则会把整个长沙捞进来
        assertEquals("长沙县", ProvinceCityCatalog.districtPrefix("长沙县"));

        // T73 §B 既有别名归并仍然生效（不能被本单覆盖掉）
        assertEquals("郑州管城", ProvinceCityCatalog.districtPrefix("郑州管城回族区"));
        assertEquals("广州番禺", ProvinceCityCatalog.districtPrefix("广州番禺区"));

        // 去「区」后能同时命中两种写法的例子
        assertEquals("长沙望城", ProvinceCityCatalog.districtPrefix("长沙望城区"));
        assertEquals("北京通州", ProvinceCityCatalog.districtPrefix("北京通州区"));

        // 真正没有行政后缀的 district：与改前逐字一致（旧调用方在这类值上零变化）
        assertEquals("东莞南城街道", ProvinceCityCatalog.districtPrefix("东莞南城街道"));
        assertEquals("广州天河", ProvinceCityCatalog.districtPrefix("广州天河"));

        // 如实记录简单规则的副作用：「XX新区 / XX高新区」去掉「区」后剩下一个中间串。
        // 它仍是原值的前缀（不会漏原值），但可能顺带命中以该串开头的更深粒度
        // （如「成都高新西区」）。工单要求的容错只针对「区/县」后缀，
        // 这里不额外造特例，代价写进 T191 交付报告。
        assertEquals("成都高新", ProvinceCityCatalog.districtPrefix("成都高新区"));
    }
}

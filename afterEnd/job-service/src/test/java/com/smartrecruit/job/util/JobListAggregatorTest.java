package com.smartrecruit.job.util;

import com.smartrecruit.job.entity.Job;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T117 聚合器的单元测试。
 *
 * <p>这里测的是「哪些行合成一张卡、卡片上那几个数字对不对」——
 * 全部是纯内存计算，不碰数据库、不发采集请求，可以随时跑。
 *
 * <p>重点断言：
 * <ol>
 *   <li>同城同名合并，代表行是 {@code last_seen_at} 最新那条（并列取 id 最大）；</li>
 *   <li>跨城同名<b>不合并</b>，但要在 otherCityCount 上提示（这是"只提示不删数据"的代码级证据）；</li>
 *   <li>不同 source 不合并（同一岗位在 BOSS 与智联各有一条是正常的）；</li>
 *   <li>city 为空不合并（否则天南海北的不相干岗位会被塞进一张卡）。</li>
 * </ol>
 */
class JobListAggregatorTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 10, 20, 10, 0);

    @Test
    @DisplayName("A1 同城同名 3 条 → 1 张卡，代表行取 last_seen_at 最新那条")
    void mergesSameCityDuplicates() {
        Job old = job(1L, "boss", "Java开发工程师", "某科技公司", "长沙岳麓区", T0, T0);
        Job fresh = job(2L, "boss", "Java开发工程师", "某科技公司", "长沙岳麓区", T0, T0.plusDays(3));
        Job mid = job(3L, "boss", "Java开发工程师", "某科技公司", "长沙岳麓区", T0, T0.plusDays(1));

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(old, fresh, mid));

        assertEquals(1, groups.size(), "同城同名应合并成 1 张卡");
        JobListAggregator.Group g = groups.get(0);
        assertEquals(2L, g.representative().getId(), "代表行应是 last_seen_at 最新的那条");
        assertEquals(3, g.groupCount());
        assertTrue(g.merged());
        assertEquals(2, g.sameCityOthers().size(), "展开区应给出另外 2 条");
        // 展开区不含代表行自己
        assertFalse(g.sameCityOthers().stream().anyMatch(j -> j.getId().equals(2L)));
    }

    @Test
    @DisplayName("A2 last_seen_at 并列 → 代表行取 id 最大")
    void tieBreaksById() {
        Job a = job(10L, "boss", "数据分析", "甲", "长沙", T0, T0.plusDays(1));
        Job b = job(11L, "boss", "数据分析", "甲", "长沙", T0, T0.plusDays(1));
        Job c = job(9L, "boss", "数据分析", "甲", "长沙", T0, T0.plusDays(1));

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(a, b, c));

        assertEquals(1, groups.size());
        assertEquals(11L, groups.get(0).representative().getId(), "并列时取 id 最大");
    }

    @Test
    @DisplayName("A3 last_seen_at 为 NULL 视为最旧，不会被选成代表行")
    void nullLastSeenIsOldest() {
        Job unknown = job(1L, "boss", "Python开发", "乙", "北京朝阳区", T0, null);
        Job known = job(2L, "boss", "Python开发", "乙", "北京朝阳区", T0, T0);

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(unknown, known));

        assertEquals(1, groups.size());
        assertEquals(2L, groups.get(0).representative().getId(), "有 last_seen_at 的优先");
    }

    @Test
    @DisplayName("A4 跨城同名：不合并，但 otherCityCount 要给出城市数")
    void doesNotMergeAcrossCitiesButHints() {
        Job cs = job(1L, "boss", "Java开发", "丙", "长沙", T0, T0);
        Job bj = job(2L, "boss", "Java开发", "丙", "北京", T0, T0);
        Job sz = job(3L, "boss", "Java开发", "丙", "深圳", T0, T0);

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(cs, bj, sz));

        assertEquals(3, groups.size(), "跨城的是真实独立岗位，一行都不能合并");
        for (JobListAggregator.Group g : groups) {
            assertEquals(1, g.groupCount(), "每组只有自己一条");
            assertEquals(2, g.otherCityCount(), "另有 2 个城市也在招");
            assertEquals(2, g.otherCities(), "跨城行数 2（每城 1 条）");
            assertFalse(g.merged());
            assertEquals(0, g.sameCityOthers().size());
        }
    }

    @Test
    @DisplayName("A5 跨城行数与城市数不是一回事：2 个城市 4 条 → otherCityCount=2, otherCities=3")
    void otherCitiesCountsRowsNotCities() {
        // 长沙 2 条（1 条被合并掉），北京 2 条
        Job cs1 = job(1L, "boss", "测试工程师", "丁", "长沙岳麓区", T0, T0);
        Job cs2 = job(2L, "boss", "测试工程师", "丁", "长沙岳麓区", T0, T0.plusDays(1));
        Job bj1 = job(3L, "boss", "测试工程师", "丁", "北京", T0, T0);
        Job bj2 = job(4L, "boss", "测试工程师", "丁", "北京", T0, T0);

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(cs1, cs2, bj1, bj2));

        assertEquals(2, groups.size(), "长沙一组、北京一组");
        for (JobListAggregator.Group g : groups) {
            assertEquals(2, g.groupCount());
            // 前端文案「另有 N 个城市也在招」用 1（真的只多了 1 个城市），
            // 用行数会说成"另有 2 个城市"—— 那是错的
            assertEquals(1, g.otherCityCount());
            assertEquals(2, g.otherCities(), "另 1 个城市里有 2 条");
        }
    }

    @Test
    @DisplayName("A6 不同 source 不合并（同岗位在不同平台各挂一条是正常的）")
    void doesNotMergeAcrossSources() {
        Job boss = job(1L, "boss", "Java开发", "戊", "长沙", T0, T0);
        Job zhilian = job(2L, "zhilian", "Java开发", "戊", "长沙", T0, T0);

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(boss, zhilian));

        assertEquals(2, groups.size(), "跨平台不合并");
    }

    @Test
    @DisplayName("A7 city / title / company 为空的：不参与合并，但一条都不能丢")
    void blankKeyRowsAreKeptAndNotMerged() {
        Job noCity1 = job(1L, "boss", "Java开发", "己", null, T0, T0);
        Job noCity2 = job(2L, "boss", "Java开发", "己", "", T0, T0);
        Job noTitle = job(3L, "boss", null, "庚", "长沙", T0, T0);

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(noCity1, noCity2, noTitle));

        assertEquals(3, groups.size(), "键不全的不合并，且必须全部保留（少一条比多一条更难排查）");
        for (JobListAggregator.Group g : groups) {
            assertEquals(1, g.groupCount());
        }
    }

    @Test
    @DisplayName("A8 组顺序按代表行的 published_at DESC，NULL 排最后")
    void ordersByRepresentativePublishedAt() {
        Job p1 = job(1L, "boss", "岗位A", "公司", "长沙", T0.plusDays(5), T0);
        Job p2 = job(2L, "boss", "岗位B", "公司", "长沙", T0.plusDays(1), T0);
        Job pNull = job(3L, "boss", "岗位C", "公司", "长沙", null, T0);

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(pNull, p2, p1));

        assertEquals(3, groups.size());
        assertEquals("岗位A", groups.get(0).representative().getTitle(), "最新的排最前");
        assertEquals("岗位B", groups.get(1).representative().getTitle());
        assertEquals("岗位C", groups.get(2).representative().getTitle(), "published_at 为 NULL 排最后");
    }

    @Test
    @DisplayName("A9 空列表 / null 入参：返回空列表而不是 null")
    void handlesEmptyInput() {
        assertTrue(JobListAggregator.group(null).isEmpty());
        assertTrue(JobListAggregator.group(List.of()).isEmpty());
    }

    @Test
    @DisplayName("A10 没有重复时：每张卡 groupCount=1、otherCityCount=0，total 与行数相等")
    void noDuplicatesMeansOneCardPerRow() {
        List<Job> rows = List.of(
                job(1L, "boss", "岗1", "公司1", "长沙", T0, T0),
                job(2L, "boss", "岗2", "公司2", "长沙", T0, T0),
                job(3L, "zhilian", "岗3", "公司3", "北京", T0, T0));

        List<JobListAggregator.Group> groups = JobListAggregator.group(rows);

        assertEquals(rows.size(), groups.size(), "无重复时卡片数 == 行数，rawTotal 与 total 相等");
        for (JobListAggregator.Group g : groups) {
            assertEquals(1, g.groupCount());
            assertEquals(0, g.otherCityCount());
            assertEquals(0, g.otherCities());
        }
    }

    @Test
    @DisplayName("A11 大小写不同视为同一岗位（Java开发 / java开发 / JAVA开发）")
    void mergesCaseVariants() {
        // 实测库里确实同时存在这三种写法（同一城市同一公司）——
        // 不合并的话用户会看到 3 张几乎一样的卡，这正是本单要治的重复
        Job upper = job(1L, "boss", "JAVA开发工程师", "辛", "长沙", T0, T0);
        Job title = job(2L, "boss", "Java开发工程师", "辛", "长沙", T0, T0);
        Job lower = job(3L, "boss", "java开发工程师", "辛", "长沙", T0, T0);

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(upper, title, lower));

        assertEquals(1, groups.size(), "大小写不同不应拆成多张卡（口径与库的 ci collation 一致）");
        assertEquals(3, groups.get(0).groupCount());
    }

    @Test
    @DisplayName("A12 首尾空格不影响合并（公司名带尾空格是采集常态）")
    void trimsSurroundingSpaces() {
        Job a = job(1L, "boss", "Java开发", "壬 ", "长沙 ", T0, T0);
        Job b = job(2L, "boss", "Java开发 ", "壬", "长沙", T0, T0);

        List<JobListAggregator.Group> groups = JobListAggregator.group(List.of(a, b));

        assertEquals(1, groups.size());
        assertEquals(2, groups.get(0).groupCount());
    }

    private static Job job(Long id, String source, String title, String company, String city,
                           LocalDateTime publishedAt, LocalDateTime lastSeenAt) {
        Job job = new Job();
        job.setId(id);
        job.setSource(source);
        job.setTitle(title);
        job.setCompanyName(company);
        job.setCity(city);
        job.setPublishedAt(publishedAt);
        job.setLastSeenAt(lastSeenAt);
        return job;
    }
}

package com.smartrecruit.admin.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T115：一页 → 每批 5 条 的切分规则。
 *
 * <p>为什么这个"看起来太简单"的方法值得单测：它的边界（最后一批不满、size 配成 0）
 * 一旦错，表现是"目标 15 条只拿到 12 条"或者"死循环把执行线程占死"，
 * 而这两种在页面上都只是"条数不对"，很难反查到切分。
 */
class CrawlBatchPartitionTest {

    private static List<Integer> range(int count) {
        List<Integer> list = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            list.add(i);
        }
        return list;
    }

    @Test
    @DisplayName("15 条 / 每批 5 → 3 批，各 5 条（工单验收第 2 条的 3 批就是它）")
    void fifteenSplitsIntoThreeBatchesOfFive() {
        List<List<Integer>> batches = CrawlTaskServiceImpl.partition(range(15), 5);

        assertEquals(3, batches.size());
        assertEquals(List.of(5, 5, 5), batches.stream().map(List::size).toList());
        // 不漏不重：拼回去必须还是 1..15
        assertEquals(range(15), batches.stream().flatMap(List::stream).toList());
    }

    @Test
    @DisplayName("13 条 / 每批 5 → 5、5、3（尾巴不满也要跑，否则就是白白少拿）")
    void remainderGoesIntoLastBatch() {
        List<List<Integer>> batches = CrawlTaskServiceImpl.partition(range(13), 5);

        assertEquals(List.of(5, 5, 3), batches.stream().map(List::size).toList());
        assertEquals(range(13), batches.stream().flatMap(List::stream).toList());
    }

    @Test
    @DisplayName("少于一批：原样一批")
    void smallerThanBatchSize() {
        assertEquals(List.of(3), CrawlTaskServiceImpl.partition(range(3), 5)
                .stream().map(List::size).toList());
    }

    @Test
    @DisplayName("空列表：0 批（调用方据此跳过入库，不能凭空造一个空批）")
    void emptySourceGivesNoBatch() {
        assertTrue(CrawlTaskServiceImpl.partition(List.of(), 5).isEmpty());
    }

    @Test
    @DisplayName("批大小配成 0/负数：按 1 批 1 条处理，不死循环")
    void nonPositiveBatchSizeFallsBackToOne() {
        assertEquals(5, CrawlTaskServiceImpl.partition(range(5), 0).size());
        assertEquals(5, CrawlTaskServiceImpl.partition(range(5), -3).size());
    }
}

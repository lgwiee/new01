package com.smartrecruit.job.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.dto.BossJobItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T148-P1② 验收证据②：抽 50 条历史已入库数据跑校验，断言 {@code accepted=50 / rejected=0}。
 * 直接读 test/resources/t148-sample-50.json（字段名已对齐 BossJobItem 的 JSON 属性：
 * job_id / source_url / title / company / city / salary / description / source），
 * 不连任何数据库、不触发任何采集。
 */
class IngestGuardRegressionTest {

    @Test
    @DisplayName("50 条历史样本回归：accepted=50 / rejected=0（不改正常入库行为）")
    void fiftySampleRegression() throws Exception {
        IngestGuard guard = new IngestGuard(new IngestGuardProperties());
        ObjectMapper om = new ObjectMapper();

        try (InputStream in = getClass().getClassLoader().getResourceAsStream("t148-sample-50.json")) {
            assertNotNull(in, "t148-sample-50.json 必须在 test/resources 下");
            List<BossJobItem> items = om.readValue(in,
                    om.getTypeFactory().constructCollectionType(List.class, BossJobItem.class));

            assertEquals(50, items.size(), "样本应为 50 条");

            IngestGuardResult r = guard.filter(items);
            // 贴日志（验收要求"贴日志"）
            System.out.println("[T148-回归] received=" + r.getReceived()
                    + " accepted=" + r.getAccepted()
                    + " rejected=" + r.getRejected()
                    + " 原因分桶=" + r.getRejectedByReason()
                    + " 样本=" + r.getSamples());

            assertEquals(50, r.getReceived());
            assertEquals(50, r.getAccepted());
            assertEquals(0, r.getRejected());
            assertTrue(r.getRejectedByReason().isEmpty(), "不应有任何拒绝分桶");
            assertTrue(r.allAccepted());
        }
    }
}

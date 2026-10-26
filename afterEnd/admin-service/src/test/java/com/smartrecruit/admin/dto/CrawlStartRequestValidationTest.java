package com.smartrecruit.admin.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T115/工单第 4 条：未知字段不许被静默忽略。
 *
 * <p>2026-10-26 实测：请求里写 {@code targetCount: 15}，Jackson 默认忽略未知字段，
 * 于是任务按默认 30 条跑完 —— 页面显示"成功"，条数却不是要的那个数，且没有任何痕迹。
 * 这一组断言就是把这个行为钉死。
 */
class CrawlStartRequestValidationTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("把 count 写成 targetCount：必须报 400 级别错误，并且提示正确字段名")
    void rejectsTargetCountTypo() throws Exception {
        CrawlStartRequest request = mapper.readValue(
                "{\"query\":\"Java\",\"city\":\"广州\",\"targetCount\":15,\"platform\":\"zhipin\"}",
                CrawlStartRequest.class);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                request::rejectUnknownFields);
        assertTrue(error.getMessage().contains("targetCount"), "消息要指出用户写错的那个字段：" + error.getMessage());
        assertTrue(error.getMessage().contains("count"), "消息要给出正确字段名：" + error.getMessage());
        // 这一句给的是"人话"，前端能直接弹出来
        assertTrue(error.getMessage().contains("可用字段"), "消息要列出合法字段：" + error.getMessage());
    }

    @Test
    @DisplayName("正常入参（与当前前端 SpiderControl.vue 提交的字段一致）不报错")
    void acceptsFrontendPayload() throws Exception {
        // 字段清单来自 frontEnd/src/views/admin/SpiderControl.vue 的实际提交体：
        // query / city / count / pages / platform / withDetail
        CrawlStartRequest request = mapper.readValue(
                "{\"query\":\"Java\",\"city\":\"广州\",\"count\":15,\"pages\":1,"
                        + "\"platform\":\"zhipin\",\"withDetail\":true}",
                CrawlStartRequest.class);

        assertDoesNotThrow(request::rejectUnknownFields);
        assertEquals(15, request.getCount());
        assertEquals(true, request.getWithDetail());
    }

    @Test
    @DisplayName("请求体为空对象时也不该因为未知字段报错")
    void emptyObjectHasNoUnknownFields() throws Exception {
        CrawlStartRequest request = mapper.readValue("{}", CrawlStartRequest.class);
        assertDoesNotThrow(request::rejectUnknownFields);
    }
}

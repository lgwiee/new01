package com.smartrecruit.admin.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.config.CrawlTimingProperties;
import com.smartrecruit.admin.dto.CrawlStartRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T115/工单第 4 条：入参不合法要在 {@code start()} 入口就抛
 * {@link IllegalArgumentException} —— 它经全局异常处理器返回 {@code body.code=400}，
 * <b>而不是</b>静默走默认值跑一个条数不对的任务。
 *
 * <p>本类不需要 mapper / 采集端 / Feign：校验发生在任何一次 IO 之前，
 * 传 null 进来（若校验失效）会立刻 NPE，反而能证明"没走到后面"。
 */
class CrawlStartValidationTest {

    private final CrawlTimingProperties timing = new CrawlTimingProperties(180, 15, 25, 5);
    private final CrawlTaskServiceImpl service =
            new CrawlTaskServiceImpl(null, null, null, new ObjectMapper(), timing);

    private static CrawlStartRequest requestWithCount(int count) {
        CrawlStartRequest request = new CrawlStartRequest();
        request.setQuery("Java");
        request.setCity("广州");
        request.setCount(count);
        return request;
    }

    @Test
    @DisplayName("count=0：明确报错，不再被 clamp 悄悄改成 1 条")
    void countZeroIsRejected() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.start(requestWithCount(0), null));

        assertTrue(error.getMessage().contains("count"), error.getMessage());
        assertTrue(error.getMessage().contains("正整数"), error.getMessage());
        assertTrue(error.getMessage().contains("0"), "要回显用户传的值：" + error.getMessage());
    }

    @Test
    @DisplayName("count=-3：同样拒绝")
    void negativeCountIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.start(requestWithCount(-3), null));
    }

    @Test
    @DisplayName("未知字段（targetCount）：在 query 校验之前就报出来，且带正确字段名提示")
    void unknownFieldIsRejectedBeforeAnythingElse() throws Exception {
        CrawlStartRequest request = new ObjectMapper().readValue(
                "{\"query\":\"Java\",\"targetCount\":15}", CrawlStartRequest.class);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.start(request, null));
        assertTrue(error.getMessage().contains("targetCount"), error.getMessage());
        assertTrue(error.getMessage().contains("可用字段"), error.getMessage());
    }

    @Test
    @DisplayName("关键词为空仍然按老规则报错（回归：别在加校验时把它漏掉）")
    void blankQueryStillRejected() {
        CrawlStartRequest request = new CrawlStartRequest();
        request.setQuery("  ");
        assertThrows(IllegalArgumentException.class, () -> service.start(request, null));
    }
}

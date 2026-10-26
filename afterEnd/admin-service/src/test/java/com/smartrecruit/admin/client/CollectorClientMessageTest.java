package com.smartrecruit.admin.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T115/工单第 3 条：超时不能把 Spring 的原文 {@code Read timed out} 直接存给用户。
 */
class CollectorClientMessageTest {

    @Test
    @DisplayName("超时文案包含 原因 + 现状 + 建议 + 两个关键数字")
    void timeoutMessageIsHumanReadable() {
        String message = CollectorClient.timeoutMessage(15, 510);

        // 不许再出现 Spring 原文
        assertFalse(message.contains("I/O error"), "不应包含 Spring 原文 I/O error：" + message);
        assertFalse(message.contains("Read timed out"), "不应包含 Spring 原文 Read timed out：" + message);

        // 三要素：发生了什么 / 现在怎样 / 该怎么办
        assertTrue(message.contains("超时"), message);
        assertTrue(message.contains("已停止"), message);
        assertTrue(message.contains("降到 5"), message);

        // 关键数字：本批条数 + 超时秒数
        assertTrue(message.contains("15"), message);
        assertTrue(message.contains("510"), message);
    }
}

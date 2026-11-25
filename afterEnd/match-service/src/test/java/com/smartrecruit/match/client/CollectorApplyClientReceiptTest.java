package com.smartrecruit.match.client;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CollectorApplyClientReceiptTest {

    private final CollectorApplyClient client = new CollectorApplyClient("http://127.0.0.1:1");

    @Test
    void acceptsOnlyAConfirmedSendOrRecordedPreviousSend() {
        assertThat(client.interpret(200, """
                {"sent":true,"appeared":true,"at":"2026-11-24T16:00:00"}
                """).isSent()).isTrue();
        assertThat(client.interpret(200, """
                {"sent":true}
                """).isSent()).isFalse();

        CollectorApplyClient.SendResult previous = client.interpret(409, """
                {"sent":false,"alreadySent":true,"at":"2026-11-24T16:00:00"}
                """);
        assertThat(previous.isAlreadySent()).isTrue();
        assertThat(previous.getAt()).isEqualTo("2026-11-24T16:00:00");
        assertThat(client.interpret(409, """
                {"sent":false,"reason":"另一个操作正在进行"}
                """).isAlreadySent()).isFalse();
    }

    @Test
    void preservesUnconfirmedResultForTheUser() {
        CollectorApplyClient.SendResult result = client.interpret(423, """
                {"sent":false,"reason":"请先核对 BOSS 会话"}
                """);
        assertThat(result.isAlreadySent()).isFalse();
        assertThat(result.isSent()).isFalse();
        assertThat(result.getReason()).isEqualTo("请先核对 BOSS 会话");
    }
}

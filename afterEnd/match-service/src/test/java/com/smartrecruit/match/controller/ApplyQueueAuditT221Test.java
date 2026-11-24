package com.smartrecruit.match.controller;

import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.match.dto.ApplyQueueSendRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T221 加分项：真实发送挂 D 级审计注解（复用 T217 的切面，不动切面代码）。
 */
class ApplyQueueAuditT221Test {

    @Test
    @DisplayName("send 必须挂 @AuditAction(action=APPLY_SEND, level=D, targetIdParam=id)")
    void sendIsAudited() throws Exception {
        Method method = ApplyQueueController.class.getDeclaredMethod("send",
                Long.class, ApplyQueueSendRequest.class, String.class);
        AuditAction annotation = method.getAnnotation(AuditAction.class);
        assertThat(annotation).as("send 必须挂 @AuditAction").isNotNull();
        assertThat(annotation.action()).isEqualTo("APPLY_SEND");
        assertThat(annotation.level()).isEqualTo("D");
        assertThat(annotation.target()).isEqualTo("APPLY_QUEUE");
        assertThat(annotation.targetIdParam()).isEqualTo("id");
    }
}

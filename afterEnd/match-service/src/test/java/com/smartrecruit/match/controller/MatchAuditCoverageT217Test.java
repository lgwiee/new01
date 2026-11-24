package com.smartrecruit.match.controller;

import com.smartrecruit.common.audit.annotation.AuditAction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T217（用户 2026-11-24 批准的边界放宽项）：公告 send / revoke 两个 D 级端点挂审计注解。
 *
 * <p>action 与 target 按用户追加要求写死：ANNOUNCEMENT_SEND / ANNOUNCEMENT_REVOKE，
 * target=ANNOUNCEMENT，target_id 取 {@code {id}} 路径变量。
 */
class MatchAuditCoverageT217Test {

    private AuditAction annotation(String method) throws Exception {
        Method target = AnnouncementAdminController.class.getDeclaredMethod(method, Long.class, String.class);
        AuditAction action = target.getAnnotation(AuditAction.class);
        assertThat(action).as("AnnouncementAdminController#%s 必须挂 @AuditAction", method).isNotNull();
        assertThat(action.level()).isEqualTo("D");
        assertThat(action.target()).isEqualTo("ANNOUNCEMENT");
        assertThat(action.targetIdParam()).isEqualTo("id");
        return action;
    }

    @Test
    @DisplayName("公告发送与撤回的 action 正确")
    void announcementSendAndRevokeAnnotated() throws Exception {
        assertThat(annotation("send").action()).isEqualTo("ANNOUNCEMENT_SEND");
        assertThat(annotation("revoke").action()).isEqualTo("ANNOUNCEMENT_REVOKE");
    }
}

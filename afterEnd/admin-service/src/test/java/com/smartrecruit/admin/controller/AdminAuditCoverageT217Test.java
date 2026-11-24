package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.dto.CrawlStartRequest;
import com.smartrecruit.admin.dto.UserStatusRequest;
import com.smartrecruit.common.audit.annotation.AuditAction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T217：admin-service 的 7 个 D 级端点必须全挂注解，只读端点不许挂。
 *
 * <p>静态断言（不启容器）的价值：不重启也能证明"一个不漏"；
 * 真机是否真的写出库由 DSH 重启后按工单 §五.2 验证。
 */
class AdminAuditCoverageT217Test {

    private AuditAction annotation(Class<?> controller, String method, Class<?>... params) throws Exception {
        Method target = controller.getDeclaredMethod(method, params);
        AuditAction action = target.getAnnotation(AuditAction.class);
        assertThat(action).as("%s#%s 必须挂 @AuditAction", controller.getSimpleName(), method).isNotNull();
        assertThat(action.level()).isEqualTo("D");
        return action;
    }

    @Test
    @DisplayName("admin-service 7 个 D 级端点的 action / target 逐一核对")
    void allDLevelEndpointsAnnotated() throws Exception {
        assertThat(annotation(AdminController.class, "startSpider", CrawlStartRequest.class, String.class).action())
                .isEqualTo("SPIDER_START");
        assertThat(annotation(AdminController.class, "stopSpider", Long.class).action())
                .isEqualTo("SPIDER_STOP");
        assertThat(annotation(AdminController.class, "updateUserStatus", Long.class, UserStatusRequest.class).action())
                .isEqualTo("USER_STATUS_UPDATE");
        assertThat(annotation(AdminJobBackfillController.class, "backfillJd", Map.class).action())
                .isEqualTo("JOB_JD_BACKFILL");
        assertThat(annotation(AdminJobOfflineSweepController.class, "sweep", int.class, boolean.class).action())
                .isEqualTo("OFFLINE_SWEEP");
        assertThat(annotation(CollectorOpsController.class, "start").action())
                .isEqualTo("COLLECTOR_START");
        assertThat(annotation(CollectorOpsController.class, "stop").action())
                .isEqualTo("COLLECTOR_STOP");
    }

    @Test
    @DisplayName("只读的 title-filter-rules 不挂审计注解")
    void readOnlyEndpointNotAnnotated() throws Exception {
        Method list = TitleFilterRuleController.class.getDeclaredMethod("list");
        assertThat(list.getAnnotation(AuditAction.class)).isNull();
    }
}

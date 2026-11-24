package com.smartrecruit.job.controller;

import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.job.dto.JobStatusRequest;
import com.smartrecruit.job.dto.OfflineReportReviewRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T217：job-service 4 个 D 级端点的静态覆盖断言。
 */
class JobAuditCoverageT217Test {

    private AuditAction annotation(Class<?> controller, String method, Class<?>... params) throws Exception {
        Method target = controller.getDeclaredMethod(method, params);
        AuditAction action = target.getAnnotation(AuditAction.class);
        assertThat(action).as("%s#%s 必须挂 @AuditAction", controller.getSimpleName(), method).isNotNull();
        assertThat(action.level()).isEqualTo("D");
        return action;
    }

    @Test
    @DisplayName("标注核实 confirm-offline / reject、单条上下架、可信度回填全部挂注解")
    void allDLevelEndpointsAnnotated() throws Exception {
        assertThat(annotation(OfflineReportAdminController.class, "confirmOffline",
                Long.class, Map.class, String.class).action()).isEqualTo("JOB_CONFIRM_OFFLINE");
        assertThat(annotation(OfflineReportAdminController.class, "reject",
                Long.class, OfflineReportReviewRequest.class, String.class).action())
                .isEqualTo("JOB_REPORT_REJECT");
        assertThat(annotation(JobController.class, "updateStatus", Long.class, JobStatusRequest.class).action())
                .isEqualTo("JOB_STATUS_UPDATE");
        assertThat(annotation(JobController.class, "backfillCredibility", Integer.class).action())
                .isEqualTo("JOB_CREDIBILITY_BACKFILL");
    }
}

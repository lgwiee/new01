package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.service.CollectorOpsService;
import com.smartrecruit.admin.task.CollectorWatchdog;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CollectorStartAuditResultTest {
    @Test
    void reportsCollectorThatNeverStartedAsFailedForAudit() {
        CollectorOpsService ops = mock(CollectorOpsService.class);
        when(ops.start()).thenReturn(Map.of("up", false, "note", "启动超时"));
        CollectorOpsController controller = new CollectorOpsController(ops, mock(CollectorWatchdog.class));

        assertThat(controller.start().getData()).containsEntry("up", false).containsEntry("status", "FAILED");
    }
}

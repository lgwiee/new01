package com.smartrecruit.match.controller;

import com.smartrecruit.match.client.CollectorInboundItem;
import com.smartrecruit.match.service.ApplyQueueService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T230 契约钉子：路径与解析。
 *
 * <p>路径写错不会在单测里炸，只会在真机联调时 404 —— 所以用反射把
 * {@code POST /api/apply/inbound/sync} 与 {@code GET /api/apply/queue?source=} 钉在这里。
 */
class ApplyInboundContractT230Test {

    @Test
    @DisplayName("POST /api/apply/inbound/sync —— 类级 /api/apply/inbound + 方法级 /sync")
    void syncEndpointPath() throws Exception {
        RequestMapping root = ApplyInboundController.class.getAnnotation(RequestMapping.class);
        assertThat(root.value()).containsExactly("/api/apply/inbound");

        Method sync = ApplyInboundController.class.getDeclaredMethod("sync", Integer.class, String.class);
        assertThat(sync.getAnnotation(org.springframework.web.bind.annotation.PostMapping.class).value())
                .containsExactly("/sync");
        assertThat(sync.getReturnType().getSimpleName()).isEqualTo("Result");
    }

    @Test
    @DisplayName("GET /api/apply/queue 多了可选的 source 参数；原有参数一个没少")
    void queueListHasOptionalSourceParam() throws Exception {
        Method list = ApplyQueueController.class.getDeclaredMethod("list",
                String.class, String.class, String.class, int.class, int.class, String.class);
        List<String> names = java.util.Arrays.stream(list.getParameters())
                .map(p -> p.getAnnotation(RequestParam.class))
                .filter(a -> a != null)
                .map(RequestParam::value)
                .toList();
        assertThat(names).containsExactly("status", "batchId", "source", "page", "size");
    }

    @Test
    @DisplayName("采集端条目解析：error 条目保留并打标（service 计入 skipped）；字段缺失不抛；带 skills 时收下")
    void parsesCollectorItems() {
        List<CollectorInboundItem> items = CollectorInboundItem.parse(List.of(
                Map.of("peerName", "滕女士", "company", "广州浅川科技有限公司", "role", "人事主管",
                        "lastMessage", "方便发一份你的简历过来吗？", "at", "昨天",
                        "jobTitle", "初级java开发工程师", "salary", "11-16K", "city", "广州", "jobUrl", ""),
                Map.of("error", "TimeoutError: ...", "index", 1),
                Map.of("peerName", "石女士", "jobTitle", "主播", "skills", List.of(" 普通话 ", "")),
                "not-a-map"));

        assertThat(items).hasSize(3);
        assertThat(items.get(0).getPeerName()).isEqualTo("滕女士");
        assertThat(items.get(0).getJobUrl()).isNull(); // 空串按"没抓到"处理
        assertThat(items.get(0).getError()).isNull();
        assertThat(items.get(1).getError()).isEqualTo("TimeoutError: ..."); // 不能在解析层丢掉，否则数不出"几条没读到"
        assertThat(items.get(1).getIndex()).isEqualTo(1);
        assertThat(items.get(2).getSkills()).containsExactly("普通话");
    }
}

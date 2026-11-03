package com.smartrecruit.resume.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T167 配置绑定：{@code resume.parse.*} 这组 key 必须真的能落到字段上。
 *
 * <p>为什么不启动 Spring 容器：本服务的启动要连 Nacos + MySQL，验收不允许重启 8082。
 * 这里用 Spring Boot 自己的 {@link Binder}（就是容器内部用的那个实现）直接绑一遍 ——
 * 绑不上的话 {@code structure-gate.enabled} 这个**连字符 key** 会静默变成默认值，
 * 线上"关开关回滚"就会变成一句空话（页面上不会有任何报错，只是不生效）。
 *
 * <p>注意 key 的写法差异：yaml 里是 {@code structure-gate}，字段是 {@code structureGate}，
 * 靠的正是 relaxed binding。这条不测，改错一个连字符就没人发现。
 */
class ResumeParsePropertiesTest {

    private static ResumeParseProperties bind(Map<String, String> source) {
        Binder binder = new Binder(new MapConfigurationPropertySource(source));
        return binder.bind("resume.parse", Bindable.of(ResumeParseProperties.class))
                .orElseGet(ResumeParseProperties::new);
    }

    @Test
    @DisplayName("什么都不配：默认 enabled=true / 200 字 / 3 类")
    void defaultsAreSafe() {
        ResumeParseProperties p = bind(Map.of());
        assertTrue(p.getStructureGate().isEnabled(), "默认必须开着，否则工单等于没做");
        assertEquals(200, p.getMinChars());
        assertEquals(3, p.getMinSectionHits());
    }

    @Test
    @DisplayName("yaml 的 structure-gate 连字符 key 能绑到 structureGate 字段上")
    void hyphenatedKeyBinds() {
        Map<String, String> yaml = new HashMap<>();
        yaml.put("resume.parse.structure-gate.enabled", "false");
        ResumeParseProperties p = bind(yaml);
        assertFalse(p.getStructureGate().isEnabled(),
                "关开关必须真的生效，否则「改一行回滚」是假的");
        // 只关开关不该顺手改阈值
        assertEquals(200, p.getMinChars());
        assertEquals(3, p.getMinSectionHits());
    }

    @Test
    @DisplayName("阈值可改成任意值（放宽/收紧都不用改代码）")
    void thresholdsOverridable() {
        Map<String, String> yaml = new HashMap<>();
        yaml.put("resume.parse.min-chars", "120");
        yaml.put("resume.parse.min-section-hits", "2");
        ResumeParseProperties p = bind(yaml);
        assertEquals(120, p.getMinChars());
        assertEquals(2, p.getMinSectionHits());
        assertTrue(p.getStructureGate().isEnabled());
    }
}

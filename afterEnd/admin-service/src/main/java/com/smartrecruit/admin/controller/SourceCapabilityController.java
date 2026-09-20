package com.smartrecruit.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 采集端能力清单（只读）。
 *
 * <p>数据来源是 <b>生成期落盘</b>，不是运行期调 CLI：
 * 由 {@code E:\ds\_t39-gen-capabilities.py} 调 {@code boss schema}
 * （boss-agent-cli 的机读能力契约，35 条顶层命令）生成
 * {@code src/main/resources/source-capabilities.json}，本接口只把它读出来。
 *
 * <p>为什么不用「运行期 spawn boss.exe」：
 * <ul>
 *   <li>admin-service 是 Java 进程，运行期去拉一个 Python CLI 会引入跨进程 +
 *       跨语言依赖；venv 被删、CLI 不在 PATH、环境缺依赖时接口直接 500。</li>
 *   <li>能力清单只在「升级 CLI」时才变，不是每次请求都变 —— 放生成期跑一次，
 *       运行期零外部依赖、零超时风险。</li>
 *   <li>升级 boss-agent-cli 后重跑一次生成脚本即可刷新，不用改 Java 代码。</li>
 * </ul>
 *
 * <p>本接口是纯新增的只读端点，不改动任何既有业务方法。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
public class SourceCapabilityController {

    /** 生成期落盘的静态资源，见类注释里的生成脚本 */
    private static final String RESOURCE_NAME = "source-capabilities.json";

    /**
     * 这里自己 new 而不注入 Spring 的 ObjectMapper bean：
     * 本接口只做一次 JSON 解析，不参与任何序列化定制，
     * 不注入就不必依赖 JacksonAutoConfiguration 一定生效。
     */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 采集端（boss-agent-cli）能力清单。
     *
     * <p>返回的是整份清单：{@code cli} 元信息 + {@code command_count} +
     * {@code commands[]}（每条含 description / args / options）。
     * 前端要渲染能力矩阵，直接遍历 {@code commands} 即可。
     */
    @GetMapping("/source-capabilities")
    public Result<JsonNode> sourceCapabilities() {
        try (InputStream in = new ClassPathResource(RESOURCE_NAME).getInputStream()) {
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return Result.success(objectMapper.readTree(json));
        } catch (Exception e) {
            // 软失败：清单缺失不该让管理端整页报错，返回一个可展示的错误信息
            log.warn("读取采集端能力清单失败：resource={}，原因={}", RESOURCE_NAME, e.toString());
            return Result.error("采集端能力清单不可用（" + RESOURCE_NAME
                    + " 缺失或格式错误），请重跑生成脚本：python E:\\ds\\_t39-gen-capabilities.py");
        }
    }
}

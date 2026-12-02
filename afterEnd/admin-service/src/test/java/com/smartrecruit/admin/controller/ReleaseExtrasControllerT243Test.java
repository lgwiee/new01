package com.smartrecruit.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.config.ReleaseSettings;
import com.smartrecruit.admin.service.ReleaseService;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import com.smartrecruit.common.utils.JwtUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T243 验收：{@code POST /api/admin/release/extras} 的鉴权与校验。
 *
 * <p>为什么单独写一个 Controller 测试，而不是只测 Service：
 * 「谁能调这个接口」是 {@link AdminOnlyAuthFilter} 给的，不把 Filter 真挂到 MockMvc 上
 * 就测不出 401/403 —— 而这是唯一能改「下载页给所有人看的链接」的接口，
 * 权限口径必须被钉住（沿用 T217 审计接口那套写法）。
 *
 * <p>全程用 {@link TempDir}：绝不碰 {@code E:\ds\downloads\latest.json}（那份正在被 8088 直出）。
 */
class ReleaseExtrasControllerT243Test {

    private static final String MANIFEST = "{\n"
            + "  \"version\": \"1.3.5\",\n"
            + "  \"minRuntime\": \"1.2.2\",\n"
            + "  \"files\": [],\n"
            + "  \"extras\": []\n"
            + "}\n";

    @TempDir
    Path dir;

    private final ObjectMapper mapper = new ObjectMapper();

    private MockMvc mvc;

    @BeforeAll
    static void initJwt() {
        // 与同模块 T216/T217 测试同一把测试密钥：JwtUtils 拒绝在同一 JVM 内用不同密钥二次初始化
        JwtUtils.init("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", null);
    }

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(dir.resolve("latest.json"), MANIFEST, StandardCharsets.UTF_8);
        ReleaseService service = new ReleaseService(
                new ReleaseSettings(dir.toString(), 20, 400, dir.resolve("latest.json").toString()),
                new ObjectMapper());
        mvc = MockMvcBuilders
                .standaloneSetup(new ReleaseController(service))
                .addFilters(new AdminOnlyAuthFilter(new ObjectMapper(),
                        List.of(AdminOnlyAuthFilter.rule("*", "/api/admin/**"))))
                .build();
    }

    @Test
    @DisplayName("管理员保存：200，extras 落到 latest.json，其他字段不动")
    void adminCanSaveExtras() throws Exception {
        String adminToken = JwtUtils.generateToken(54L, "admin", "1");
        String body = "{\"extras\":[{\"kind\":\"mcp\",\"name\":\"TSG MCP Server 免安装包\","
                + "\"url\":\"/downloads/tsg-mcp-1.0.0.zip\",\"size\":20155,"
                + "\"sha256\":\"86b48eac41f82f0d33b17b9d88d0a1b427bc80046aa5784f4102afbeea809b23\"}]}";

        mvc.perform(post("/api/admin/release/extras")
                        .header(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.extras[0].kind").value("mcp"))
                .andExpect(jsonPath("$.data.extras[0].sizeText").value("19.7 KB"));

        JsonNode written = mapper.readTree(Files.readString(dir.resolve("latest.json"), StandardCharsets.UTF_8));
        assertEquals("1.3.5", written.path("version").asText(), "version 不能被这次保存动到");
        assertEquals(1, written.path("extras").size());
        assertEquals("/downloads/tsg-mcp-1.0.0.zip", written.path("extras").get(0).path("url").asText());
    }

    @Test
    @DisplayName("裸数组也收（curl 手调时少写一层括号）")
    void rawArrayBodyIsAccepted() throws Exception {
        String adminToken = JwtUtils.generateToken(54L, "admin", "1");
        mvc.perform(post("/api/admin/release/extras")
                        .header(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"kind\":\"mcp-wheel\",\"name\":\"whl\",\"url\":\"/downloads/a.whl\"}]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1));
    }

    @Test
    @DisplayName("坏 URL：真 HTTP 400，且原因里点名 url")
    void badUrlIsRejectedWith400() throws Exception {
        String adminToken = JwtUtils.generateToken(54L, "admin", "1");
        mvc.perform(post("/api/admin/release/extras")
                        .header(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"kind\":\"mcp\",\"name\":\"n\",\"url\":\"/api/admin/users\"}]"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("url")));

        String onDisk = Files.readString(dir.resolve("latest.json"), StandardCharsets.UTF_8);
        assertEquals(MANIFEST, onDisk, "400 之后清单必须一个字节都没动");
    }

    @Test
    @DisplayName("普通用户 token：403（这个接口能改所有人看到的下载链接）")
    void normalUserIsForbidden() throws Exception {
        String userToken = JwtUtils.generateToken(7L, "seeker", "0");
        mvc.perform(post("/api/admin/release/extras")
                        .header(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isForbidden());

        assertTrue(Files.readString(dir.resolve("latest.json"), StandardCharsets.UTF_8).contains("\"extras\": []"),
                "被拦下的请求不能改文件");
    }

    @Test
    @DisplayName("不带 token：401")
    void anonymousIsUnauthorized() throws Exception {
        mvc.perform(post("/api/admin/release/extras")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isUnauthorized());
    }
}

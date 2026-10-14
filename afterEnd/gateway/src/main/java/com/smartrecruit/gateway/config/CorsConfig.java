package com.smartrecruit.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.util.ArrayList;
import java.util.List;

/**
 * 跨域配置。
 *
 * <p><b>T79/F5 改了什么（原实现有缺陷，已实测复现）</b>：
 * 原来这里写的是 {@code config.addAllowedOriginPattern("*")}，
 * 同时又 {@code setAllowCredentials(true)}。这两条叠加的含义是：
 * 「把<b>任意一个</b>来请求的 Origin 原样反射回去，并且允许它带凭证」。
 *
 * <p>实测证据（2026-10-13，对 8080 网关直发）：
 * <pre>
 *   OPTIONS /api/job/list
 *   Origin: https://evil.example
 *   ⇒ Access-Control-Allow-Origin: https://evil.example
 *     Access-Control-Allow-Credentials: true
 * </pre>
 * 也就是说任意一个恶意站点都能带着用户的 Cookie / Authorization 读取 /api/** 的响应。
 * 注意 {@code allowCredentials} 本身不是坏事（前端确实要带 Authorization），
 * 根因在于<b>它和"反射任意来源"同时成立</b>。
 *
 * <p><b>改法</b>：显式来源白名单 —— 用 {@code addAllowedOrigin}（精确字符串匹配）
 * 而不是 {@code addAllowedOriginPattern}（通配）。黑名单改成白名单：
 * 不在名单里的来源，Spring 的 {@code DefaultCorsProcessor} 会直接回 <b>403 且不写 ACAO 头</b>，
 * 浏览器据此拦截响应，而不是"先给了再指望对方不要"。
 *
 * <p><b>为什么还要留 {@code allowCredentials(true)}</b>：本项目所有鉴权接口的 token
 * 走 {@code Authorization} 请求头（见前端 {@code request.js}），跨源的 5173 开发态
 * 必须带上它，去掉会直接让登录态全丢。白名单 + 允许凭证是合法组合；
 * 只有 {@code "*"} + 允许凭证才是被浏览器规范禁止的那个组合。
 */
@Configuration
public class CorsConfig {

    /**
     * 未显式配置时的兜底来源：覆盖「开发态 5173」与「nginx 部署态 8088」。
     *
     * <p>⚠️ <b>上 ECS / 换成自己域名后必须在 application.yaml 里补一行</b>，
     * 否则浏览器会看到 "blocked by CORS policy" 而后端日志一切正常 ——
     * 这是本项目最容易误判的现象之一：服务端没报错、接口也通，只有浏览器在拦。
     */
    private static final List<String> DEFAULT_ORIGINS = List.of(
            "http://localhost:5173",
            "http://127.0.0.1:5173",
            "http://localhost:8088",
            "http://127.0.0.1:8088"
    );

    /**
     * 逗号分隔的来源白名单，配 application.yaml 的 {@code app.cors.allowed-origins}。
     * 留空 ⇒ 回落到 {@link #DEFAULT_ORIGINS}。
     */
    @Value("${app.cors.allowed-origins:}")
    private List<String> configuredOrigins;

    @Bean
    public CorsWebFilter corsWebFilter() {
        CorsConfiguration config = new CorsConfiguration();

        for (String origin : resolveOrigins()) {
            // 精确匹配。刻意不用 addAllowedOriginPattern —— 那正是本次缺陷的入口。
            config.addAllowedOrigin(origin);
        }
        config.addAllowedHeader("*");
        config.addAllowedMethod("*");
        // 只有当 allowedOrigins 里不存在 "*" 时这条才合法（CorsConfiguration 会校验并抛异常）。
        // resolveOrigins() 已经把 "*" 过滤掉，所以这里不会启动失败。
        config.setAllowCredentials(true);
        config.addExposedHeader("Authorization");

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);

        return new CorsWebFilter(source);
    }

    /**
     * 取白名单：配置优先，未配或被污染则回落默认值。
     *
     * <p>这里显式丢掉 {@code "*"}：一是它是本条缺陷的根因；二是真配了它，
     * {@code setAllowCredentials(true)} 会直接抛 IllegalArgumentException 让网关起不来 ——
     * 与其让服务在启动阶段炸掉，宁可默默地回落到安全默认值。
     */
    private List<String> resolveOrigins() {
        List<String> raw = (configuredOrigins == null || configuredOrigins.isEmpty())
                ? DEFAULT_ORIGINS
                : configuredOrigins;

        List<String> cleaned = new ArrayList<>();
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            String origin = item.trim();
            if (origin.isEmpty() || "*".equals(origin)) {
                continue;
            }
            cleaned.add(origin);
        }
        return cleaned.isEmpty() ? DEFAULT_ORIGINS : cleaned;
    }
}

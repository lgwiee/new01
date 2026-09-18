package com.smartrecruit.common.config;

import com.smartrecruit.common.utils.JwtUtils;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * JWT 密钥 / 有效期的配置注入器。
 *
 * <p><b>为什么单独有这个类</b>：{@code JwtUtils} 是**纯静态工具类**，全站 50 余处按
 * {@code JwtUtils.xxx()} 静态调用（其中 12 处还把 {@code HEADER_NAME} / {@code TOKEN_PREFIX}
 * 写进注解，必须是编译期常量）。把它整体改造成 Spring Bean 会波及全部调用方，
 * 所以在不破坏静态签名的前提下，用本类在启动时把配置**注入静态字段**。
 *
 * <p><b>为什么放在 {@code com.smartrecruit.common.config}</b>：五个业务的
 * {@code @SpringBootApplication} 都声明了
 * {@code scanBasePackages = {..., "com.smartrecruit.common"}}，
 * 因此本类会被自动扫描到，<b>服务侧零改动、六个 application.yaml 都不用动</b>。
 * （gateway 无参注解且不依赖 common，但它本来就不做 JWT 校验，见答辩口径里的"已知局限"。）
 *
 * <p><b>密钥来源</b>：配置项 {@code app.jwt.secret}。
 * 命名口径与 {@code KeyCipherService} 的 {@code app.crypto.key} / {@code APP_CRYPTO_KEY} 保持一致 ——
 * 即按 Spring 的宽松绑定规则，环境变量名是 <b>{@code APP_JWT_SECRET}</b>
 * （{@code app.jwt.secret} 全大写、点换成下划线）。
 *
 * <p><b>为什么这里写成了两层占位符 {@code ${app.jwt.secret:${JWT_SECRET:}}}</b>：
 * 2026-09-18 实测发现，只写 {@code ${app.jwt.secret:}} 时，设环境变量 {@code JWT_SECRET}
 * <b>完全无效</b>（Spring 会把 {@code JWT_SECRET} 绑定成属性 {@code jwt.secret}，
 * 而不是 {@code app.jwt.secret}），启动日志仍是"内置兜底值"。
 * 而 {@code APP_JWT_SECRET} 是生效的（已用 A/B 双探针实测，见 T36 交付报告 §2）。
 * 由于 {@code application.yaml} 在本仓库被 gitignore、换机器不会带过去，
 * 靠"在 yaml 里写一行 {@code app.jwt.secret: ${JWT_SECRET:}}"来建立映射是不可靠的，
 * 所以把兼容写在源码（受版本控制）里：
 * <ul>
 *   <li>规范名 {@code APP_JWT_SECRET}（Spring 原生规则，与 {@code APP_CRYPTO_KEY} 对齐）——优先级更高；</li>
 *   <li>别名 {@code JWT_SECRET}（{@code test-resume/gen_token.py} 与需求文档里用的名字）——作为兜底。</li>
 * </ul>
 * 两者都没配 → 退化为内置开发兜底密钥（行为与改造前一致）。
 *
 * <p><b>未配置时的行为</b>：退化为内置开发兜底密钥（<b>取值与改造前逐字节相同</b>，
 * 因此已签发 token 继续有效、演示零风险），并在启动日志 WARN。
 * <b>如实说明</b>：这做到的是"从源码硬编码 → 配置可覆盖"，默认值仍在配置文件/仓库里可见，
 * 不是"密钥不可见"。要让密钥真正不可见需引入配置中心（Nacos）或部署时注入，
 * 属另一项工程量，本阶段未做。
 */
@Slf4j
@Component
public class JwtSecretInitializer {

    private final String configuredSecret;
    private final Long configuredExpirationMs;

    public JwtSecretInitializer(
            @Value("${app.jwt.secret:${JWT_SECRET:}}") String configuredSecret,
            @Value("${app.jwt.expiration-ms:0}") Long configuredExpirationMs) {
        this.configuredSecret = configuredSecret;
        this.configuredExpirationMs = configuredExpirationMs;
    }

    @PostConstruct
    public void init() {
        boolean blank = configuredSecret == null || configuredSecret.isBlank();
        JwtUtils.init(configuredSecret, configuredExpirationMs);

        if (blank) {
            log.warn("app.jwt.secret 未配置（环境变量 APP_JWT_SECRET / JWT_SECRET 都没设），"
                    + "正在使用内置的开发兜底密钥签发/校验 JWT。"
                    + "交付/部署前请配置独立密钥，"
                    + "否则任何拿到这份代码（或仓库里 test-resume/gen_token.py）的人"
                    + "都能自行签发任意角色的 token。");
        } else {
            // 只报"配好了"，绝不回显密钥本身（与 KeyCipherService 一致）。
            log.info("app.jwt.secret 已配置，JWT 签发/校验就绪（密钥不落日志）。");
        }
    }
}

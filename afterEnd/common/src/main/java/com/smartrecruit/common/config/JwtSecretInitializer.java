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
 * 两者都没配 → **启动失败**（旧表述"退化为内置开发兜底密钥"已于 2026-09-22 失效，
 * 见下面"未配置时的行为"一节）。
 *
 * <p><b>未配置时的行为（2026-09-22 起已改）</b>：<b>直接抛异常、应用启动失败</b>。
 * 改造前是"WARN 一句，然后退化为源码里写死的开发兜底密钥"—— 那个兜底值等于公开
 * （源码就是交付物），实测可自铸 {@code role=1} 的 token 并绕过全部鉴权校验。
 * 现在宁可起不来，也不带着一把公开的钥匙静默运行：
 * **"配了但没生效"和"没配却以为配了"，都必须在启动时立刻暴露。**
 *
 * <p>⚠️ 因此**部署/本机开发都必须先设 {@code APP_JWT_SECRET}**；
 * `E:\ds\start-services.ps1` 里已加了同样的前置守卫（没有密钥就拒绝启动），
 * 这样即使有人绕过启动脚本（IDE / {@code mvn spring-boot:run}），也会在这里被拦住。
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
        if (blank) {
            // ⛔ 2026-09-22：由「WARN + 回退到源码里的公开兜底密钥」改为**启动即失败**。
            //
            // 原因（已实测）：源码里那把兜底密钥是公开的，而源码就是交付物本身。
            // 任何人拿到它就能自铸 role=1 的 token —— 实测对 /api/admin/dashboard、
            // /api/user/list、/api/job/crawl-summary 全部放行 HTTP 200，
            // 也就是把 T51/T54/T56 加的鉴权全部绕过。
            // 所以「没配密钥」必须是**响亮的启动失败**，而不是静默降级。
            throw new IllegalStateException(
                    "app.jwt.secret 未配置（环境变量 APP_JWT_SECRET / JWT_SECRET 都没设），拒绝启动。\n"
                            + "  为什么不能默认：默认值写在源码里 = 公开，任何人都能自铸管理员 token。\n"
                            + "  修法：设 APP_JWT_SECRET（用户级或进程级），然后重启服务。\n"
                            + "  要求：≥ 32 字节（HS256 要求 256 bit）；短于此会被 JwtUtils.init 拦下并单独报错。\n"
                            + "  例：$b = New-Object byte[] 32; [System.Security.Cryptography.RandomNumberGenerator]::Fill($b); "
                            + "$env:APP_JWT_SECRET = (($b | ForEach-Object { $_.ToString('x2') }) -join '')");
        }
        JwtUtils.init(configuredSecret, configuredExpirationMs);
        // 只报"配好了"，绝不回显密钥本身（与 KeyCipherService 一致）。
        log.info("app.jwt.secret 已配置，JWT 签发/校验就绪（密钥不落日志）。");
    }
}

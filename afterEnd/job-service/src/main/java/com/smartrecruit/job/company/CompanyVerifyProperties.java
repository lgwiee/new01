package com.smartrecruit.job.company;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * T29 工商核验的配置项。
 *
 * <p><b>为什么全部可配而不是写死常量：</b>
 * 交付的机器上 {@code tyc} 装在 {@code %APPDATA%\npm}，但换一台机器这个路径就变了；
 * 演示前如果机器没装 CLI 或没登录，只需要把 {@code enabled} 置 false，
 * 系统回到纯本地规则 —— 而不是现场改代码。这也是 {@link NoopCompanyVerifier}
 * 存在的意义。
 *
 * <p>配置示例（application.yaml）：
 * <pre>
 * smart-recruit:
 *   company-verify:
 *     enabled: true
 *     cli-path: C:\Users\xxx\AppData\Roaming\npm\tyc.cmd
 *     timeout-seconds: 20
 *     output-dir: ${java.io.tmpdir}/smart-recruit-tyc
 * </pre>
 */
@Data
@Component
@ConfigurationProperties(prefix = "smart-recruit.company-verify")
public class CompanyVerifyProperties {

    /**
     * 是否启用真实核验。false 时装配 {@link NoopCompanyVerifier}。
     *
     * <p>默认 false：新环境（未装 CLI / 未登录）应当能直接跑起来，
     * 而不是启动就报缺凭证。
     */
    private boolean enabled = false;

    /**
     * CLI 可执行文件的绝对路径。
     *
     * <p>Windows 上 npm 全局安装生成 {@code tyc}（无扩展名）、{@code tyc.cmd}、
     * {@code tyc.ps1} 三个文件。<b>这里要填 {@code .cmd}</b> —— 见
     * {@link TycCliRunner} 里关于为什么不用 .ps1 的说明。
     */
    private String cliPath = "";

    /** 单次 CLI 调用超时（秒）。冷启动慢，默认 20。 */
    private int timeoutSeconds = CompanyVerifyConstants.DEFAULT_TIMEOUT_SECONDS;

    /** CLI 输出落盘目录。留空则用系统临时目录。 */
    private String outputDir = "";

    /** 单次批量核验上限。 */
    private int maxBatch = CompanyVerifyConstants.MAX_BATCH;

    /** 有效超时值：配置非法（≤0）时回落到默认值，避免 waitFor(0) 立刻超时。 */
    public int effectiveTimeoutSeconds() {
        return timeoutSeconds > 0 ? timeoutSeconds : CompanyVerifyConstants.DEFAULT_TIMEOUT_SECONDS;
    }
}

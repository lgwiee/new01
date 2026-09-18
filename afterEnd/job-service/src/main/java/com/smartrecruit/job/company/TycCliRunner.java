package com.smartrecruit.job.company;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * {@code tyc} CLI 的执行器。
 *
 * <p><b>四个实测踩出来的设计决定，都不是拍脑袋：</b>
 * <ol>
 *   <li><b>走 ProcessBuilder 调 CLI，不直连 {@code api.tianyancha.com}。</b>
 *       DSH 实测过直连：TLS 握手失败 / 被 WAF 挡回 418。CLI 自己维护凭证与签名，
 *       我们不该、也没法复刻那套。</li>
 *   <li><b>用 {@code tyc.cmd} 而不是 {@code tyc.ps1}。</b>
 *       两者都是 npm 生成的包装脚本。走 {@code .ps1} 要拼
 *       {@code powershell -NoProfile -Command "& '路径' 参数…"}，
 *       路径与中文参数都要处理引号转义，任何一处错了都是难查的静默失败。
 *       {@code cmd.exe /c tyc.cmd} 由 CreateProcess 直接传 Unicode 命令行，
 *       没有二次解析。</li>
 *   <li><b>输出一律走 {@code --output-file} 落盘再按 UTF-8 读，绝不读 stdout。</b>
 *       实测：CLI 往控制台写的是 UTF-8 字节，Windows 控制台按 GBK 解成乱码，
 *       {@code chcp 65001} 也救不回来；而 {@code --output-file} 落盘的是纯 UTF-8
 *       （文件头三字节 {@code 23 20 73} = {@code "# s"}，无 BOM 无乱码）。</li>
 *   <li><b>PATH 里要含 npm 全局目录。</b> {@code tyc.cmd} 内部会去找
 *       {@code node} 与 {@code node_modules}，不把 npm 目录塞进子进程 PATH，
 *       在"从 IDE 启动 JVM"这种继承环境不完整的场景会报找不到命令。</li>
 * </ol>
 *
 * <p><b>串行化：</b>{@link #CLI_LOCK} 保证同一时刻只有一个 CLI 在跑。
 * 需求书 §3.1 明确要求"不并发调用（单线程串行，避免额度突刺）"。
 */
@Slf4j
public class TycCliRunner {

    /** 全局串行锁。CLI 调用是额度动作，不许并发。 */
    private static final ReentrantLock CLI_LOCK = new ReentrantLock(true);

    /**
     * 进程内 CLI 累计调用次数。
     *
     * <p><b>为什么要有这个计数器：</b>需求书 §4 判据 6 要求"同一公司连查 2 次，
     * 第 2 次不发 CLI 调用"，判据 3 要求给出"本次验证总共调用了多少次"。
     * 靠日志数行数是不可靠的（日志可能滚动/被覆盖），一个能直接读出来的计数器
     * 才是证据。它是<b>观测用的</b>，不参与任何业务判断。
     */
    private static final AtomicLong CALL_COUNTER = new AtomicLong();

    /** 读取进程内累计 CLI 调用次数（观测用，见 {@link #CALL_COUNTER}）。 */
    public static long cliCallCount() {
        return CALL_COUNTER.get();
    }

    private final CompanyVerifyProperties properties;

    public TycCliRunner(CompanyVerifyProperties properties) {
        this.properties = properties;
    }

    /** 一次 CLI 调用的结果。 */
    public static final class CallResult {

        private final boolean ok;
        private final int exitCode;
        private final String markdown;
        private final String errorNote;

        CallResult(boolean ok, int exitCode, String markdown, String errorNote) {
            this.ok = ok;
            this.exitCode = exitCode;
            this.markdown = markdown;
            this.errorNote = errorNote;
        }

        /** 调用是否成功（正常退出且拿到了输出文件）。 */
        public boolean isOk() {
            return ok;
        }

        public int getExitCode() {
            return exitCode;
        }

        /** CLI 的 Markdown 输出内容；失败时为 null。 */
        public String getMarkdown() {
            return markdown;
        }

        /** 失败原因（含 CLI 的错误原文）。成功时为 null。 */
        public String getErrorNote() {
            return errorNote;
        }
    }

    /**
     * 执行一次 CLI 调用。
     *
     * <p><b>本方法不抛异常</b>：所有失败路径都转成 {@code CallResult(ok=false)}，
     * 由上层翻译成 {@code UNKNOWN} 结论。外部工具不可用不该让接口 500。
     *
     * @param args CLI 子命令与参数（不含 {@code --output-file}，本方法自己加）
     */
    public CallResult run(List<String> args) {
        Path outputFile = null;
        Path stdoutFile = null;
        Path stderrFile = null;
        CLI_LOCK.lock();
        try {
            if (!isCliConfigured()) {
                return new CallResult(false, -1, null,
                        "未配置 tyc CLI 路径（smart-recruit.company-verify.cli-path），跳过核验。");
            }

            Path workDir = outputDir();
            Files.createDirectories(workDir);

            // 到这里才算"真的要发起一次调用"，计数器加一。
            // 未配置 CLI / 匿名公司名等提前返回的路径不计入 —— 那些确实没发出去。
            CALL_COUNTER.incrementAndGet();

            String token = UUID.randomUUID().toString().substring(0, 8);
            outputFile = workDir.resolve("tyc-" + token + ".md");
            stdoutFile = workDir.resolve("tyc-" + token + ".out");
            stderrFile = workDir.resolve("tyc-" + token + ".err");

            List<String> command = buildCommand(args, outputFile);
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectOutput(stdoutFile.toFile());
            builder.redirectError(stderrFile.toFile());
            builder.environment().put("PATH", buildPath());

            log.info("调用天眼AI CLI：{} {}（超时 {}s，串行）",
                    baseName(properties.getCliPath()), args, properties.effectiveTimeoutSeconds());

            Process process = builder.start();
            boolean finished = process.waitFor(properties.effectiveTimeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(3, TimeUnit.SECONDS);
                log.warn("tyc CLI 超时（{}s）：{}", properties.effectiveTimeoutSeconds(), args);
                return new CallResult(false, -1, null,
                        "天眼AI 调用超时（" + properties.effectiveTimeoutSeconds() + " 秒未返回），本次不判定。");
            }

            int exitCode = process.exitValue();
            String stderr = readConsoleQuietly(stderrFile);
            String stdout = readConsoleQuietly(stdoutFile);
            // 输出文件是 CLI 用 --output-file 落的盘，实测为纯 UTF-8，不走编码回退
            String markdown = readQuietly(outputFile);

            if (exitCode != 0) {
                log.warn("tyc CLI 退出码 {}：{}；输出={}", exitCode, args, errorSummary(stderr, stdout));
                return new CallResult(false, exitCode, null, describeFailure(exitCode, stderr, stdout));
            }
            if (markdown == null || markdown.isBlank()) {
                return new CallResult(false, exitCode, null, "天眼AI 返回为空，本次不判定。");
            }
            return new CallResult(true, exitCode, markdown, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CallResult(false, -1, null, "核验被中断。");
        } catch (IOException e) {
            log.warn("tyc CLI 启动失败：{}", e.getMessage());
            return new CallResult(false, -1, null, "无法启动天眼AI CLI：" + e.getMessage());
        } finally {
            CLI_LOCK.unlock();
            deleteQuietly(stdoutFile);
            deleteQuietly(stderrFile);
        }
    }

    /** CLI 是否已配置可用。 */
    public boolean isCliConfigured() {
        String path = properties.getCliPath();
        return path != null && !path.isBlank();
    }

    /**
     * 拼命令行。
     *
     * <p>{@code .cmd}/{@code .bat} 走 {@code cmd.exe /c}；{@code .ps1} 走
     * {@code powershell -NoProfile -File}（兜底，不推荐）；其余当可执行文件直接调。
     */
    List<String> buildCommand(List<String> args, Path outputFile) {
        String cli = properties.getCliPath();
        String lower = cli.toLowerCase(Locale.ROOT);
        List<String> command = new ArrayList<>();
        if (lower.endsWith(".cmd") || lower.endsWith(".bat")) {
            command.add("cmd.exe");
            command.add("/c");
            command.add(cli);
        } else if (lower.endsWith(".ps1")) {
            command.add("powershell.exe");
            command.add("-NoProfile");
            command.add("-ExecutionPolicy");
            command.add("Bypass");
            command.add("-File");
            command.add(cli);
        } else {
            command.add(cli);
        }
        command.addAll(args);
        command.add("--output-file");
        command.add(outputFile.toAbsolutePath().toString());
        return command;
    }

    /** 子进程 PATH：npm 全局目录 + 现有 PATH。 */
    private String buildPath() {
        StringBuilder path = new StringBuilder();
        Path cli = Paths.get(properties.getCliPath());
        Path npmDir = cli.getParent();
        if (npmDir != null) {
            path.append(npmDir.toAbsolutePath());
        }
        String existing = System.getenv("PATH");
        if (existing != null && !existing.isBlank()) {
            if (path.length() > 0) {
                path.append(';');
            }
            path.append(existing);
        }
        return path.toString();
    }

    private Path outputDir() {
        String configured = properties.getOutputDir();
        if (configured != null && !configured.isBlank()) {
            return Paths.get(configured);
        }
        return Paths.get(System.getProperty("java.io.tmpdir"), "smart-recruit-tyc");
    }

    /** 把 CLI 失败原因翻成给用户看的一句话。额度类错误原样转述，不重试。 */
    private String describeFailure(int exitCode, String stderr, String stdout) {
        String raw = errorSummary(stderr, stdout);
        if (raw == null || raw.isBlank()) {
            return "天眼AI 调用失败（退出码 " + exitCode + "）。";
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("quota") || lower.contains("额度") || lower.contains("insufficient")
                || lower.contains("402") || lower.contains("已用完") || lower.contains("payment")) {
            // 需求书约束 7：额度报错如实转述，不许重试烧额度
            return "天眼AI 额度报错（原样转述）：" + raw;
        }
        if (lower.contains("login") || lower.contains("auth") || lower.contains("token")
                || lower.contains("未登录") || lower.contains("unauthorized")) {
            return "天眼AI 未登录或凭证失效（原样转述）：" + raw;
        }
        return "天眼AI 调用失败（退出码 " + exitCode + "）：" + raw;
    }

    /**
     * 汇总 CLI 的错误输出，最多取前 3 行。
     *
     * <p><b>为什么不能只取第一行（实测踩到的）：</b>额度用尽时 CLI 输出的是两行 ——
     * <pre>
     * 请求失败: core/tools/call HTTP 402
     * 今日有效工具调用次数已用完
     * </pre>
     * 第一行只有一个技术性的 402；<b>告诉用户"怎么了、什么时候能再用"的是第二行</b>。
     * 只取第一行，等于把"如实转述"做成了一句没用的技术噪音，
     * 用户看完还是不知道该怎么办。
     */
    private String errorSummary(String... candidates) {
        StringBuilder summary = new StringBuilder();
        for (String text : candidates) {
            if (text == null) {
                continue;
            }
            for (String line : text.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (summary.length() > 0) {
                    summary.append(" / ");
                }
                summary.append(trimmed);
                if (summary.length() >= 3 * 60) {
                    return CompanyVerifyConstants.fit(summary.toString(), 220);
                }
            }
            if (summary.length() > 0) {
                // 优先用 stderr；它为空才看 stdout
                break;
            }
        }
        return summary.length() == 0 ? null : CompanyVerifyConstants.fit(summary.toString(), 220);
    }

    private String readQuietly(Path file) {
        if (file == null || !Files.exists(file)) {
            return null;
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 读子进程的控制台输出（stdout / stderr），带编码回退。
     *
     * <p><b>为什么不能只按 UTF-8 读：</b>{@code --output-file} 落盘的是纯 UTF-8（已实测），
     * 但 CLI 往<b>控制台</b>写的报错信息在中文 Windows 上是 GBK/OEM 936。
     * 只按 UTF-8 解会得到一堆替换字符或直接空字符串 —— 后果是
     * "额度报错如实转述"这条硬约束落不了地：用户只会看到"调用失败"，
     * 看不到"额度不足，将于 X 重置"，而后者才是他要的信息。
     *
     * <p>策略：先 UTF-8 解。若出现替换字符（U+FFFD）说明解错了，改用 GBK 重解。
     * 两边都能解时不赌，用没有替换字符的那个。
     */
    private String readConsoleQuietly(Path file) {
        if (file == null || !Files.exists(file)) {
            return null;
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            return null;
        }
        if (bytes.length == 0) {
            return null;
        }
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (utf8.indexOf('\uFFFD') < 0) {
            return utf8;
        }
        try {
            String gbk = new String(bytes, java.nio.charset.Charset.forName("GBK"));
            return gbk.indexOf('\uFFFD') < 0 ? gbk : utf8;
        } catch (RuntimeException e) {
            // 极端环境没有 GBK 字符集：退回 UTF-8 结果，至少不是 null
            return utf8;
        }
    }

    private void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 临时文件删不掉不是错误，下次同名前缀也不会复用（名字带 UUID）
        }
    }

    private String baseName(String path) {
        if (path == null) {
            return "";
        }
        int slash = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }
}

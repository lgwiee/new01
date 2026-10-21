package com.smartrecruit.admin.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.File;
import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 采集端的「环境检查 / 启动」运维能力（T89）。
 *
 * <p>背景：task 47 因采集端 8000 没起来而失败（Connection refused），
 * 页面上却只显示一个"失败"红标 —— 管理员无从知道第一步该把采集端拉起来。
 * 这组能力把「探测 + 拉起」搬进管理台页面。
 *
 * <p><b>与 {@code CollectorClient} 的分工</b>：那边是采集业务调用
 * （超时 180s，跟着任务走）；这边是运维探测，必须**秒级失败**——
 * 采集端 DOWN 时 /health 是连接拒绝、立刻抛错，绝不能让页面等 10 秒。
 * 所以独立持有短超时的 RestClient，不共用。
 *
 * <p><b>安全口径</b>：{@link #start()} 只执行写死的白名单脚本
 * {@code E:\ds\start-collector.ps1}，不接受任何外部传入的命令、路径或参数；
 * 两个入口都挂在 {@code /api/admin/**} 下，由 {@code SecurityConfig} 的
 * {@code AdminOnlyAuthFilter} 保证仅管理员可调。全程不落任何凭证。
 */
@Slf4j
@Service
public class CollectorOpsService {

    /**
     * 唯一允许执行的启动脚本。这是刻意写死的白名单 —— 任何"把路径当参数"
     * 的写法都会把 RCE 大门敞开给持有管理员 token 的人。换脚本 = 改代码。
     */
    private static final String START_SCRIPT = "E:\\ds\\start-collector.ps1";

    /** 启动后等待采集端上线的上限（工单口径：最多 60s）。 */
    private static final Duration START_TIMEOUT = Duration.ofSeconds(60);

    private static final Duration POLL_INTERVAL = Duration.ofSeconds(2);

    private final String baseUrl;
    private final RestClient probeClient;

    /**
     * 防并发闸门：两个管理员同时点「启动采集端」时只放一个进去，
     * 避免起两个 uvicorn 抢 8000 端口（后起的会 bind 失败退出，但日志里
     * 会留下一堆没必要的报错，还可能干扰正在启动的那一个）。
     */
    private final AtomicBoolean starting = new AtomicBoolean(false);

    /** T95 任务3：人工停止标记时间戳；看门狗在标记后 10 分钟内不自动拉起。由 {@link #markManualStop()} 设置。 */
    private volatile long manualStopAtMs = 0;

    public CollectorOpsService(@Value("${collector.base-url}") String baseUrl) {
        this.baseUrl = baseUrl;

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.probeClient = RestClient.builder()
                .requestFactory(factory)
                .build();
    }

    /**
     * 探测采集端 {@code /health}。
     *
     * <p>DOWN 是正常答案（返回 {@code up:false} + 原因），不是接口错误 ——
     * 页面要的是"状态"，不是"报错"。采集端 /health 返回
     * {@code {status, service, version, platforms, ...}}，这里透传
     * version / platforms / status 供页面展示。
     */
    public Map<String, Object> health() {
        return probe();
    }

    /**
     * 启动采集端：已在运行则直接返回（幂等）；否则执行白名单脚本，
     * 轮询 /health 最多 {@value #START_TIMEOUT} 的秒数后返回最终状态。
     *
     * <p><b>两个必须注意的实现细节</b>（都是踩过坑的）：
     * <ol>
     *   <li><b>不 waitFor 脚本进程</b>：start-collector.ps1 是前台阻塞设计
     *       （uvicorn 不退出，这是它作为计划任务根进程的刻意安排），
     *       等它等于这个请求永远不返回。分离启动，靠轮询确认结果。</li>
     *   <li><b>stdout 必须重定向到文件</b>：uvicorn 会持续输出访问日志，
     *       如果输出挂在没人读的管道上，缓冲区写满后采集端进程会整个卡死。</li>
     * </ol>
     */
    public Map<String, Object> start() {
        Map<String, Object> before = probe();
        if (Boolean.TRUE.equals(before.get("up"))) {
            before.put("started", false);
            before.put("note", "采集端已在运行，无需启动");
            return before;
        }

        if (!starting.compareAndSet(false, true)) {
            Map<String, Object> busy = new LinkedHashMap<>();
            busy.put("up", false);
            busy.put("note", "已有一次启动正在进行，请稍候再试");
            return busy;
        }

        try {
            // 日志落在系统临时目录（java.io.tmpdir），启动失败时能拿它定位原因；
            // 文件路径会随响应返回给前端，管理员可以直接去翻。
            File logFile = File.createTempFile("collector-boot-", ".log");
            ProcessBuilder pb = new ProcessBuilder(
                            "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                            "-File", START_SCRIPT)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile));
            Process process = pb.start();
            log.info("已拉起采集端启动脚本 {}，输出日志：{}", START_SCRIPT, logFile.getAbsolutePath());

            long deadline = System.currentTimeMillis() + START_TIMEOUT.toMillis();
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(POLL_INTERVAL.toMillis());

                Map<String, Object> result = probe();
                if (Boolean.TRUE.equals(result.get("up"))) {
                    result.put("started", true);
                    result.put("logFile", logFile.getAbsolutePath());
                    return result;
                }

                // 脚本进程提前退出（如被安全策略拦截、venv 缺失）就别傻等满 60s
                if (!process.isAlive()) {
                    result.put("started", true);
                    result.put("note", "启动脚本已退出但采集端仍未上线，原因见日志："
                            + logFile.getAbsolutePath());
                    return result;
                }
            }

            Map<String, Object> timeout = probe();
            timeout.put("started", true);
            timeout.put("note", "等待 " + START_TIMEOUT.getSeconds()
                    + "s 内未检测到采集端上线，原因见日志：" + logFile.getAbsolutePath());
            return timeout;

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("启动等待被中断", e);
        } catch (Exception e) {
            log.error("启动采集端失败", e);
            throw new RuntimeException("启动采集端失败：" + e.getMessage(), e);
        } finally {
            starting.set(false);
        }
    }

    /**
     * T95 任务3：记录「人工停止」标记。管理台在主动停掉采集端（维护 / 排错）后调用，
     * 看门狗在标记后 10 分钟内不会自动把它拉起，避免"刚停就被看门狗拉起来"。
     */
    public void markManualStop() {
        manualStopAtMs = System.currentTimeMillis();
        log.info("已记录采集端人工停止标记，看门狗 10 分钟内不会自动拉起");
    }

    /**
     * T95 任务3：是否在最近的 {@code d} 内被人工停止过。看门狗据此跳过自动拉起。
     */
    public boolean isManualStopWithin(Duration d) {
        return manualStopAtMs != 0
                && (System.currentTimeMillis() - manualStopAtMs) < d.toMillis();
    }

    /** 采一次 /health：通 = up:true + 版本/平台；不通 = up:false + 原因。 */
    private Map<String, Object> probe() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            Map<String, Object> body = probeClient.get()
                    .uri(URI.create(baseUrl + "/health"))
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
            out.put("up", true);
            out.put("version", body == null ? null : body.get("version"));
            out.put("platforms", body == null ? Collections.emptyList() : body.get("platforms"));
            out.put("status", body == null ? null : body.get("status"));
        } catch (Exception e) {
            out.put("up", false);
            out.put("reason", e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + abbreviate(e.getMessage())));
        }
        return out;
    }

    /** 探测失败原因只留一句，别把整个堆栈塞给前端。 */
    private String abbreviate(String message) {
        if (message == null) {
            return "";
        }
        String trimmed = message.trim();
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200) + "...";
    }
}

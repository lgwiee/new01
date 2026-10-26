package com.smartrecruit.admin.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 发布管理（T128）的配置来源：发布目录 + 两个包的大小上限。
 *
 * <h3>为什么单开一个类，而不是把路径写在 Controller 里</h3>
 * <ul>
 *   <li>发布目录是<b>机器相关</b>的东西（现在在 {@code E:\TSG-UserTool\dist}，
 *       以后可能搬到服务器上的 {@code /opt/tsg/dist}）。写在 Controller 里意味着
 *       "换一台机器要改 Java 源码再重新编译"，而它本质是一条配置。</li>
 *   <li>大小上限要和 {@code spring.servlet.multipart.max-file-size} 对齐看：
 *       容器层先兜一个 400MB 的总闸，本类再按 kind 分档（App 20MB / Runtime 400MB）。
 *       两处数字写在一起，改的时候不会只改一半。</li>
 * </ul>
 *
 * <p><b>默认值为什么是这两个数</b>：来自 {@code E:\TSG-UserTool\dist} 的实际产物 ——
 * App 包 318KB（含 collector 源码 + api_server + 控制台页面），
 * Runtime 包 255MB（含 embeddable Python + 依赖 + 浏览器扩展）。
 * 20MB 给 App 留了 60 倍余量，400MB 给 Runtime 留了 1.5 倍余量，
 * 既不会误拒正常包，也不至于让人把误选的 2GB 文件传上来。
 *
 * <p>配置写坏（空路径、0 或负数上限）时回落到默认值，理由同
 * {@link CrawlTimingProperties}：宁可回到"能用的默认"，也不要算出一个 0 字节上限
 * 把所有上传都拒掉。
 */
@Slf4j
@Component
public class ReleaseSettings {

    /** 发布目录默认值。与 {@code 刷新发布清单.ps1} 的 -DistDir 默认值一致。 */
    private static final String DEFAULT_DIST_DIR = "E:\\TSG-UserTool\\dist";

    private static final long DEFAULT_MAX_APP_SIZE_MB = 20L;

    private static final long DEFAULT_MAX_RUNTIME_SIZE_MB = 400L;

    private final Path distDir;

    private final long maxAppSizeMb;

    private final long maxRuntimeSizeMb;

    public ReleaseSettings(
            @Value("${app.release.dist-dir:}") String distDir,
            @Value("${app.release.max-app-size-mb:20}") long maxAppSizeMb,
            @Value("${app.release.max-runtime-size-mb:400}") long maxRuntimeSizeMb) {
        String effective = (distDir == null || distDir.isBlank()) ? DEFAULT_DIST_DIR : distDir.trim();
        this.distDir = Paths.get(effective).toAbsolutePath().normalize();
        this.maxAppSizeMb = positiveOr(maxAppSizeMb, DEFAULT_MAX_APP_SIZE_MB);
        this.maxRuntimeSizeMb = positiveOr(maxRuntimeSizeMb, DEFAULT_MAX_RUNTIME_SIZE_MB);
        // 启动时打一行：这是"配置到底生效了没有"唯一的证伪手段
        // （本项目踩过"环境变量名写错、静默不生效、以为在测降级其实打真实服务"的坑）。
        log.info("发布管理：dist 目录 = {}，App 上限 = {} MB，Runtime 上限 = {} MB",
                this.distDir, this.maxAppSizeMb, this.maxRuntimeSizeMb);
    }

    /** 发布物所在目录（已规范化为绝对路径）。 */
    public Path getDistDir() {
        return distDir;
    }

    /** App 包大小上限（字节）。 */
    public long maxAppBytes() {
        return maxAppSizeMb * 1024 * 1024;
    }

    /** Runtime 包大小上限（字节）。 */
    public long maxRuntimeBytes() {
        return maxRuntimeSizeMb * 1024 * 1024;
    }

    public long getMaxAppSizeMb() {
        return maxAppSizeMb;
    }

    public long getMaxRuntimeSizeMb() {
        return maxRuntimeSizeMb;
    }

    private static long positiveOr(long value, long fallback) {
        return value > 0 ? value : fallback;
    }
}

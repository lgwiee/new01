package com.smartrecruit.admin.service;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartrecruit.admin.config.ReleaseSettings;
import com.smartrecruit.admin.dto.ReleasePackageView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * 发布管理（T128）：把「丢一个 zip」变成「清单跟着更新」。
 *
 * <h3>它替人做的四件事</h3>
 * <ol>
 *   <li><b>收包</b>：先落到同目录的临时文件，校验全过了才原子改名进 dist ——
 *       绝不"边传边覆盖"。传到一半断网，dist 里那个能用的旧包必须还在。</li>
 *   <li><b>同内容短路（T129）</b>：落盘时顺手算 sha256，与 dist 里同名包一致就<b>一个字节都不写</b>，
 *       直接回 {@code unchanged=true}。同版本重传是最常见的操作，不该去碰那个文件
 *       （更不该因为目标被占用/只读而 500）。</li>
 *   <li><b>验包</b>：能当 zip 打开、包内有该层的元数据（{@code app/app-info.json} /
 *       {@code runtime.json}）、文件名与包内版本一致、版本不降级、大小不超档。</li>
 *   <li><b>记指纹</b>：算 sha256 并顺手刷新同名 {@code .sha256} 文件
 *       （{@code <hash> *<文件名>}，与 {@code Get-FileHash} 落盘的格式一致）。</li>
 *   <li><b>重写清单</b>：按 {@code 刷新发布清单.ps1} 的口径生成 {@code version.json}，
 *       旧 notes 一条不丢、新的排前面、去重。</li>
 * </ol>
 *
 * <h3>为什么版本号从<b>文件名</b>取、写清单时又从<b>包内</b>取</h3>
 * 这两处必须分开看，混起来就会出现"清单说 1.2.5、实际发的是 1.2.4"：
 * <ul>
 *   <li>列表与版本单调性判断用<b>文件名</b>（{@code TSG-UserTool-App-x.y.z.zip}）——
 *       上传时已经强制校验过"文件名 x.y.z == 包内 version"，所以两者等价，而文件名不用解压。</li>
 *   <li>写 {@code version.json} 用<b>包内</b> {@code app-info.version} / {@code minRuntime} ——
 *       这是启动器真正读的那一份（{@code launcher.py:432} 读 {@code minRuntime}）。</li>
 * </ul>
 *
 * <h3>和脚本的关系</h3>
 * {@code POST /api/admin/release/manifest} 是 {@code 刷新发布清单.ps1 -Apply} 的等价物：
 * 同样的取值来源、同样的字段顺序、同样的 notes 合并规则。
 * 唯一多出来的是「先备份成 {@code version.json.bak-yyyyMMddHHmmss}」——
 * 脚本用 {@code .bak-HHmmss}，本接口用带日期的（工单指定），两者互不冲突。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReleaseService {

    /** App 层发布包。 */
    public static final String KIND_APP = "app";

    /** Runtime 层发布包。 */
    public static final String KIND_RUNTIME = "runtime";

    private static final String PRODUCT = "TSG-UserTool";

    private static final String MANIFEST_NAME = "version.json";

    private static final String APP_INFO_SUFFIX = "app/app-info.json";

    private static final String RUNTIME_INFO_SUFFIX = "runtime.json";

    private static final String SHA256_SUFFIX = ".sha256";

    /** 同内容短路时回给页面的那句话（工单 T129 指定）。 */
    private static final String SKIPPED_MESSAGE = "内容一致，已跳过写入";

    /** 包内元数据文件的读取上限。防 zip 炸弹：元数据 json 正常只有几 KB。 */
    private static final long MAX_METADATA_BYTES = 512L * 1024L;

    private static final Pattern APP_PACKAGE =
            Pattern.compile("^TSG-UserTool-App-(\\d+\\.\\d+\\.\\d+)\\.zip$");

    private static final Pattern RUNTIME_PACKAGE =
            Pattern.compile("^TSG-UserTool-Runtime-(\\d+\\.\\d+\\.\\d+)\\.zip$");

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    /** T243：附加下载里 kind / name / note 的长度上限（够用就好，防一条脏数据把页面撑坏）。 */
    private static final int MAX_EXTRA_KIND_LENGTH = 32;

    private static final int MAX_EXTRA_NAME_LENGTH = 200;

    private static final int MAX_EXTRA_NOTE_LENGTH = 500;

    /** T243：url 允许的第二种形态（绝对地址）。站内形态由 {@code validateExtraUrl} 单独判。 */
    private static final Pattern ABSOLUTE_HTTP_URL =
            Pattern.compile("^https?://[^\\s/]+(/[^\\s]*)?$", Pattern.CASE_INSENSITIVE);

    private static final DateTimeFormatter BACKUP_STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /**
     * {@code built_at} 的格式，与 ps1 的 {@code (Get-Date).ToString('yyyy-MM-ddTHH:mm:sszzz')} 一致：
     * 秒级、带时区偏移、**不带**小数秒。
     *
     * <p>为什么刻意去掉小数秒：{@code ISO_OFFSET_DATE_TIME} 直接格式化 now() 会写成
     * {@code 2026-10-26T22:25:41.2447353+08:00}（7 位纳秒）。这仍然是合法 ISO-8601，
     * 但和脚本产出的清单长得不一样 —— 而这个文件是**跨语言**被读的
     * （PowerShell 脚本、Python 启动器），没有必要去赌每个解析器都容忍小数秒。
     */
    private static final DateTimeFormatter BUILT_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    private static final DateTimeFormatter ISO_OFFSET = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final ReleaseSettings settings;

    private final ObjectMapper objectMapper;

    /**
     * sha256 结果缓存（按 路径 + 大小 + mtime 命中）。
     *
     * <p>为什么要有它：列表接口要展示 dist 里每个包的指纹，而 Runtime 包是 255MB ——
     * 7 个包全量重算一次要读 1.5GB，页面每次刷新都要等好几秒。
     * 缓存键带上 size 与 mtime，文件一变（重新发布）自然失效，不会返回旧指纹。
     */
    private final Map<String, HashCacheEntry> hashCache = new ConcurrentHashMap<>();

    // ==================================================================
    // 1. 概览：当前清单 + dist 里的包
    // ==================================================================

    /**
     * 当前清单 + dist 目录里的包列表（按修改时间倒序）。
     *
     * <p>全程只读，不改任何文件。`warnings` 是给人看的"哪里不对"，
     * 数组为空表示这一屏自洽。
     */
    public Map<String, Object> overview() {
        Path dist = settings.getDistDir();
        List<String> warnings = new ArrayList<>();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("distDir", dist.toString());
        data.put("limits", limits());

        // T243：附加下载（latest.json 的 extras）。
        // 读失败只进 warnings，不影响这一屏的其他信息 —— 「下载页清单坏了」不该让管理员
        // 连上传安装包的按钮都看不见。这也是为什么这里用宽松的 readWebManifestOrNull
        // 而不是抛异常：概览是只读屏，坏数据应该被看见而不是把页面打成空白。
        Path webManifestPath = settings.getWebManifest();
        JsonNode webManifest = readWebManifestOrNull(webManifestPath, warnings);
        data.put("webManifest", webManifestPath.toString());
        data.put("webManifestFile", Files.isRegularFile(webManifestPath) ? fileInfo(webManifestPath) : null);
        data.put("extras", extrasOf(webManifest, warnings));

        boolean exists = Files.isDirectory(dist);
        data.put("distExists", exists);
        if (!exists) {
            warnings.add("发布目录不存在：" + dist + "（检查 app.release.dist-dir 配置）");
            data.put("manifest", null);
            data.put("manifestFile", null);
            data.put("packages", List.of());
            data.put("latestApp", null);
            data.put("latestRuntime", null);
            data.put("warnings", dedupe(warnings));
            return data;
        }

        Path manifestPath = dist.resolve(MANIFEST_NAME);
        JsonNode manifest = null;
        Map<String, Object> manifestFile = null;
        if (Files.isRegularFile(manifestPath)) {
            manifestFile = fileInfo(manifestPath);
            try {
                manifest = objectMapper.readTree(Files.readString(manifestPath, StandardCharsets.UTF_8));
            } catch (Exception e) {
                // 清单坏了不该让整页 500：页面上还要能看见包列表和「重建清单」按钮
                warnings.add("version.json 存在但解析失败（" + rootMessage(e) + "），可点「重建清单」重写");
            }
        } else {
            warnings.add("dist 里没有 version.json —— 点「重建清单」会按现有包生成一份");
        }
        data.put("manifest", manifest);
        data.put("manifestFile", manifestFile);

        List<ReleasePackageView> packages = listPackages(warnings);
        ReleasePackageView latestApp = firstOfKind(packages, KIND_APP);
        ReleasePackageView latestRuntime = firstOfKind(packages, KIND_RUNTIME);
        data.put("packages", packages);
        data.put("latestApp", latestApp);
        data.put("latestRuntime", latestRuntime);

        // minRuntime 与实际 Runtime 版本的一致性提示。
        // 口径完全照 刷新发布清单.ps1:68-70 —— 脚本把"两者不等"当告警，
        // 因为 App 声明的 minRuntime 就是"至少要有这个版本的 Runtime"，
        // 打包流程里两边是一起升的，出现不等通常是只重打了 App 层。
        String minRuntime = text(manifest, "minRuntime");
        if (minRuntime != null && latestRuntime != null && !minRuntime.equals(latestRuntime.version())) {
            warnings.add("清单 minRuntime(" + minRuntime + ") 与 dist 里最新 Runtime("
                    + latestRuntime.version() + ") 不一致：" + latestRuntime.name()
                    + " 已发布，但 App 声明的最低 Runtime 还是 " + minRuntime);
        }
        data.put("warnings", dedupe(warnings));
        return data;
    }

    // ==================================================================
    // 2. 上传：校验 + 落盘
    // ==================================================================

    /**
     * 收一个发布包。
     *
     * <p><b>校验顺序是刻意排的</b>（由便宜到贵，越早拒掉越不浪费）：
     * kind → 文件非空 → 文件名规范 → 大小上限 → 能当 zip 打开 → 包内元数据 →
     * 文件名与包内版本一致 → 版本不降级 → 落盘。
     * 前面每一步都要求"能给出明确原因"，因为页面上要原样展示这句话。
     *
     * @param file           表单字段 {@code file}
     * @param kind           {@code app} 或 {@code runtime}
     * @param allowDowngrade 允许版本降级（回滚场景，默认 false）
     * @param operatorId     操作者 userId（只用于审计日志，来自 token）
     */
    public Map<String, Object> upload(MultipartFile file, String kind, boolean allowDowngrade, Long operatorId) {
        String kindNorm = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
        if (!KIND_APP.equals(kindNorm) && !KIND_RUNTIME.equals(kindNorm)) {
            throw reject("kind 只能是 app 或 runtime，收到「" + kind + "」");
        }
        if (file == null || file.isEmpty()) {
            throw reject("没有收到文件：表单字段名必须是 file，且文件不能为 0 字节");
        }

        String fileName = baseName(file.getOriginalFilename());
        boolean isApp = KIND_APP.equals(kindNorm);
        Matcher matcher = (isApp ? APP_PACKAGE : RUNTIME_PACKAGE).matcher(fileName);
        if (!matcher.matches()) {
            if (isApp) {
                throw reject("文件名不符合发布规范：" + fileName + "；App 包必须叫 "
                        + "TSG-UserTool-App-<主>.<次>.<修订>.zip（例如 TSG-UserTool-App-1.2.5.zip）");
            }
            throw reject("文件名不符合发布规范：" + fileName + "；Runtime 包必须叫 "
                    + "TSG-UserTool-Runtime-<主>.<次>.<修订>.zip（例如 TSG-UserTool-Runtime-1.2.3.zip）");
        }
        String fileVersion = matcher.group(1);

        long maxBytes = isApp ? settings.maxAppBytes() : settings.maxRuntimeBytes();
        long maxMb = isApp ? settings.getMaxAppSizeMb() : settings.getMaxRuntimeSizeMb();
        if (file.getSize() > maxBytes) {
            throw reject("包太大：" + humanSize(file.getSize()) + "，超过 "
                    + kindNorm + " 包上限 " + maxMb + " MB");
        }

        Path dist = settings.getDistDir();
        try {
            Files.createDirectories(dist);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建/访问发布目录 " + dist + "：" + rootMessage(e), e);
        }

        Path temp = null;
        try {
            temp = Files.createTempFile(dist, ".upload-", ".zip.part");
            // 边落盘边算指纹：multipart 的输入流只能读一次，这一步顺手把 sha256 算出来，
            // 后面的「同内容短路」就不用把刚写下的 255MB 再读一遍。
            MessageDigest digest = newDigest();
            try (InputStream in = file.getInputStream();
                 DigestOutputStream out = new DigestOutputStream(Files.newOutputStream(temp), digest)) {
                in.transferTo(out);
            }
            String newHash = toHex(digest.digest());

            // multipart 的 getSize() 在极端情况下可能是 -1（未解析长度），
            // 所以落盘后再按真实字节复核一次 —— 大小上限是硬约束，不能只信报文头。
            long size = Files.size(temp);
            if (size == 0) {
                throw reject("文件是空的（0 字节）：" + fileName);
            }
            if (size > maxBytes) {
                throw reject("包太大：" + humanSize(size) + "，超过 "
                        + kindNorm + " 包上限 " + maxMb + " MB");
            }

            // ── 能当 zip 打开 + 包内元数据 ────────────────────────────────
            JsonNode meta = readPackagedJson(temp, fileName, isApp
                    ? APP_INFO_SUFFIX
                    : RUNTIME_INFO_SUFFIX);

            List<String> warnings = new ArrayList<>();
            String declaredVersion;
            if (isApp) {
                declaredVersion = requireField(meta, "version", fileName + " 内的 " + APP_INFO_SUFFIX);
                String minRuntime = requireField(meta, "minRuntime", fileName + " 内的 " + APP_INFO_SUFFIX);
                if (!declaredVersion.equals(fileVersion)) {
                    // 这一条不是吹毛求疵：清单里的 version 取自包内，
                    // 而"哪个包最新"是按文件名+时间判断的。两者不一致会直接让清单指向错的版本。
                    throw reject("包内版本与文件名不一致：文件名写 " + fileVersion
                            + "，包内 app-info.version 是 " + declaredVersion
                            + "。请按包内版本重命名后再传（或重新打包）");
                }
                ReleasePackageView latestRuntime = firstOfKind(listPackages(new ArrayList<>()), KIND_RUNTIME);
                if (latestRuntime != null && !minRuntime.equals(latestRuntime.version())) {
                    warnings.add("包内 minRuntime=" + minRuntime + "，而 dist 里最新 Runtime 是 "
                            + latestRuntime.version() + "（" + latestRuntime.name() + "）——"
                            + "若 App 需要新 Runtime，请先上传 Runtime，否则启动器会拦旧 Runtime");
                }
            } else {
                declaredVersion = text(meta, "runtime_version");
                if (declaredVersion == null || declaredVersion.isBlank()) {
                    // Runtime 包不强制文件名与 runtime_version 相等（清单不读它），
                    // 但缺字段要提示：这正是 ps1 里 rtInfo 取不到版本时的情形。
                    warnings.add("Runtime 包内 " + RUNTIME_INFO_SUFFIX + " 没有 runtime_version 字段"
                            + "（清单仍会用 sha256，但页面无法核对版本）");
                } else if (!declaredVersion.trim().equals(fileVersion)) {
                    warnings.add("Runtime 包内 runtime_version=" + declaredVersion.trim()
                            + "，与文件名 " + fileVersion + " 不一致（版本以文件名为准）");
                }
            }

            // ── 版本单调性 ───────────────────────────────────────────────
            String currentLatest = latestVersionOfKind(kindNorm);
            boolean downgrade = currentLatest != null && compareVersions(fileVersion, currentLatest) < 0;
            if (downgrade && !allowDowngrade) {
                throw reject("版本降级被拒绝：新包 " + fileVersion + " < dist 里现有最新 "
                        + currentLatest + "。这是回滚操作，请确认后连带 allowDowngrade=true 再传");
            }
            if (downgrade) {
                warnings.add("已按 allowDowngrade 放行降级：" + fileVersion + " < 现有最新 "
                        + currentLatest + "。清单重建后会指向这个低版本");
            }
            boolean sameVersion = currentLatest != null && compareVersions(fileVersion, currentLatest) == 0;

            // ── 落盘：同内容直接短路；内容不同才备份旧包 + 覆盖 ────────────
            Path target = dist.resolve(fileName);
            boolean replaced = Files.exists(target);

            // 短路判据：存在 + 是普通文件 + 大小相同 + sha256 相同。
            // 先比大小是为了省掉一次全量读 —— Runtime 包 255MB，大小不同就不用算了。
            boolean unchanged = replaced
                    && Files.isRegularFile(target)
                    && sizeOf(target) == size
                    && newHash.equals(sha256(target));
            String backupName = null;

            if (unchanged) {
                // 同一份包重传：dist 里那个文件一个字节都不动（连 mtime 都不变），
                // 也就绕开了「目标被占用 / 只读」这类写权限问题 —— 这正是 T129 报的 500 场景。
                Files.deleteIfExists(temp);
                temp = null;
            } else {
                if (replaced && Files.isRegularFile(target)) {
                    // 仅当内容不同才备份：避免"自己覆盖自己"留下一堆同内容的 .bak
                    backupName = fileName + ".bak-" + OffsetDateTime.now().format(BACKUP_STAMP);
                    moveReplacing(target, dist.resolve(backupName));
                    Path oldSidecar = sidecarOf(target);
                    if (Files.exists(oldSidecar)) {
                        moveReplacing(oldSidecar, dist.resolve(backupName + SHA256_SUFFIX));
                    }
                    if (sameVersion) {
                        warnings.add("同版本覆盖：版本号仍是 " + fileVersion + "，但内容变了"
                                + "（旧包已备份为 " + backupName + "）。"
                                + "客户端通常只比版本号，这批用户可能不会重新下载 —— 除非不得已，请升版本号");
                    }
                }
                // 带 REPLACE_EXISTING：目标已存在是"同版本重传"的常态，不能因此 500
                moveReplacing(temp, target);
                temp = null; // 已被移走，finally 里不要再删
                writeSidecar(target, newHash);
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("kind", kindNorm);
            data.put("fileName", fileName);
            data.put("version", fileVersion);
            data.put("size", size);
            data.put("sizeText", humanSize(size));
            data.put("sha256", newHash);
            data.put("sha256Prefix", prefix12(newHash));
            data.put("sidecarName", fileName + SHA256_SUFFIX);
            data.put("replaced", replaced);
            data.put("backupName", backupName);
            data.put("previousLatestVersion", currentLatest);
            data.put("allowDowngrade", allowDowngrade);
            data.put("unchanged", unchanged);
            data.put("written", !unchanged);
            data.put("message", unchanged
                    ? SKIPPED_MESSAGE
                    : (backupName != null
                            ? "已覆盖 " + fileName + "，旧包备份为 " + backupName
                            : "已写入 " + fileName));
            data.put("warnings", dedupe(warnings));
            if (isApp) {
                data.put("minRuntime", text(meta, "minRuntime"));
            } else {
                data.put("runtimeVersion", text(meta, "runtime_version"));
            }

            // 审计（工单 §5）：谁、什么时候、传了什么、sha256、结果 —— 只写日志，不建表
            if (unchanged) {
                log.info("发布包上传跳过（内容与 dist 里的一致）：operator={} kind={} file={} size={} sha256={} version={}",
                        operatorLabel(operatorId), kindNorm, fileName, size, newHash, fileVersion);
            } else {
                log.info("发布包上传成功：operator={} kind={} file={} size={} sha256={} version={} replaced={} backup={}",
                        operatorLabel(operatorId), kindNorm, fileName, size, newHash, fileVersion, replaced, backupName);
            }
            for (String w : warnings) {
                log.warn("发布包上传告警：operator={} file={} -> {}", operatorLabel(operatorId), fileName, w);
            }
            return data;
        } catch (AccessDeniedException e) {
            // 目标被别的进程开着（7-Zip / 资源管理器预览 / 启动器）或只读 —— 最常见的原因，
            // 必须单独说清楚，只回一句 "写入发布目录失败：a -> b" 管理员无从下手。
            throw new IllegalStateException("写入发布目录失败：目标文件被占用或只读（" + rootMessage(e)
                    + "）。请关闭占用该文件的程序（7-Zip / 资源管理器预览 / 启动器）后重试", e);
        } catch (FileAlreadyExistsException e) {
            throw new IllegalStateException("写入发布目录失败：目标已存在且未能替换 —— " + rootMessage(e), e);
        } catch (IOException e) {
            throw new IllegalStateException("写入发布目录失败：" + rootMessage(e), e);
        } finally {
            // 任何异常路径（校验失败 / 改名失败 / 只读被拒）都要把 .part 带走，
            // 不能让 dist 里留下一堆 .upload-*.zip.part（T129 §3）
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    log.warn("清理上传临时文件失败：{}，原因：{}", temp, e.toString());
                }
            }
        }
    }

    // ==================================================================
    // 3. 重建清单（等价于 刷新发布清单.ps1 -Apply）
    // ==================================================================

    /**
     * 依据 dist 里现有的包重写 {@code version.json}。
     *
     * @param notes      本次发布说明（可空）；非空时排在最前面
     * @param operatorId 操作者 userId（审计日志）
     */
    public Map<String, Object> rebuildManifest(String notes, Long operatorId) {
        Path dist = settings.getDistDir();
        if (!Files.isDirectory(dist)) {
            throw reject("发布目录不存在：" + dist + "，无法重建清单");
        }
        List<String> warnings = new ArrayList<>();
        List<ReleasePackageView> packages = listPackages(warnings);

        ReleasePackageView app = firstOfKind(packages, KIND_APP);
        ReleasePackageView runtime = firstOfKind(packages, KIND_RUNTIME);
        if (app == null) {
            throw reject("dist 里找不到 App 包（TSG-UserTool-App-x.y.z.zip），无法生成清单");
        }
        if (runtime == null) {
            throw reject("dist 里找不到 Runtime 包（TSG-UserTool-Runtime-x.y.z.zip），无法生成清单");
        }

        Path appPath = dist.resolve(app.name());
        Path runtimePath = dist.resolve(runtime.name());
        long appSize = sizeOf(appPath);

        JsonNode appInfo = readPackagedJson(appPath, app.name(), APP_INFO_SUFFIX);
        String version = requireField(appInfo, "version", app.name() + " 内的 " + APP_INFO_SUFFIX);
        String minRuntime = requireField(appInfo, "minRuntime", app.name() + " 内的 " + APP_INFO_SUFFIX);
        JsonNode runtimeInfo = readPackagedJson(runtimePath, runtime.name(), RUNTIME_INFO_SUFFIX);
        String runtimeVersion = text(runtimeInfo, "runtime_version");

        // 哈希 + .sha256 比对（与 ps1:59-67 同一件事：不一致只告警，不阻断）
        String appSha;
        String runtimeSha;
        try {
            appSha = sha256(appPath);
            runtimeSha = sha256(runtimePath);
        } catch (IOException e) {
            throw new IllegalStateException("读取发布包计算 sha256 失败：" + rootMessage(e), e);
        }
        compareWithSidecar(appPath, appSha, warnings);
        compareWithSidecar(runtimePath, runtimeSha, warnings);
        if (runtimeVersion != null && !minRuntime.equals(runtimeVersion.trim())) {
            warnings.add("app-info.minRuntime(" + minRuntime + ") 与 Runtime 实际版本("
                    + runtimeVersion.trim() + ") 不一致");
        }

        Path manifestPath = dist.resolve(MANIFEST_NAME);
        JsonNode old = null;
        if (Files.isRegularFile(manifestPath)) {
            try {
                old = objectMapper.readTree(Files.readString(manifestPath, StandardCharsets.UTF_8));
            } catch (Exception e) {
                // 旧清单坏了也要能重建 —— 这正是这个按钮存在的意义之一。
                // 但必须说清楚：坏掉的那份里 notes 取不出来，只能靠备份文件找回。
                warnings.add("旧 version.json 解析失败（" + rootMessage(e)
                        + "），本次无法继承它的 notes；原文件已备份，可从备份里手工找回");
            }
        }

        List<String> oldNotes = notesOf(old);
        List<String> added = new ArrayList<>();
        if (notes != null && !notes.isBlank()) {
            added.add(notes.trim());
        }
        added.add("发布 " + version + "：App " + app.name() + " / Runtime " + runtime.name()
                + "，minRuntime " + minRuntime);
        // 去重规则与 ps1 的 `Select-Object -Unique` 等价：保留第一次出现的位置
        LinkedHashSet<String> merged = new LinkedHashSet<>(added);
        merged.addAll(oldNotes);

        ObjectNode out = objectMapper.createObjectNode();
        // 字段顺序刻意与 ps1:81-95 的 [ordered] 一致 —— 这样和脚本产物 diff 起来是"零噪音"，
        // 一眼能看出到底是哪个值变了，而不是满屏重排。
        out.put("schema", 1);
        out.put("product", PRODUCT);
        out.put("version", version);
        out.put("channel", firstNonBlank(text(old, "channel"), "stable"));
        out.put("minRuntime", minRuntime);
        out.put("runtimeUrl", firstNonBlank(text(old, "runtimeUrl"), ""));
        out.put("runtimeSha256", runtimeSha);
        out.put("appUrl", firstNonBlank(text(old, "appUrl"), ""));
        out.put("appSha256", appSha);
        out.put("appSize", appSize);
        out.put("built_at", OffsetDateTime.now().format(BUILT_AT));
        // api_version 沿用旧清单（脚本也是沿用，不取包内值）：它描述的是"接口契约版本"，
        // 由打包流程手工维护，重建清单不该悄悄改掉它。
        out.put("api_version", firstNonBlank(text(old, "api_version"), ""));
        ArrayNode notesArray = out.putArray("notes");
        for (String note : merged) {
            notesArray.add(note);
        }

        String json;
        try {
            json = objectMapper.writer(MANIFEST_PRETTY_PRINTER).writeValueAsString(out) + "\n";
        } catch (Exception e) {
            throw new IllegalStateException("序列化清单失败：" + rootMessage(e), e);
        }

        String backupName = null;
        try {
            if (Files.isRegularFile(manifestPath)) {
                backupName = nextBackupName(dist);
                Files.copy(manifestPath, dist.resolve(backupName));
            }
            // 先写临时文件再原子改名：写一半断电也不会留下半份清单
            Path tempManifest = Files.createTempFile(dist, ".version-", ".json.part");
            try {
                Files.writeString(tempManifest, json, StandardCharsets.UTF_8);
                moveReplacing(tempManifest, manifestPath);
            } finally {
                Files.deleteIfExists(tempManifest);
            }
        } catch (IOException e) {
            throw new IllegalStateException("写入 version.json 失败：" + rootMessage(e), e);
        }

        log.info("发布清单已重建：operator={} version={} app={} sha={} runtime={} sha={} notes +{} / 共 {} backup={}",
                operatorLabel(operatorId), version, app.name(), prefix12(appSha),
                runtime.name(), prefix12(runtimeSha), added.size(), merged.size(), backupName);
        for (String w : warnings) {
            log.warn("发布清单重建告警：{}", w);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("manifest", out);
        data.put("manifestFile", fileInfo(manifestPath));
        data.put("backupName", backupName);
        data.put("notesAdded", added);
        data.put("notesTotal", merged.size());
        data.put("warnings", dedupe(warnings));
        return data;
    }

    // ==================================================================
    // 3b. 附加下载（T243）：latest.json 的 extras 字段
    // ==================================================================

    /**
     * 当前「附加下载」列表（只读，容错）。
     *
     * <p>给管理员页面回显用：<b>坏条目也照实返回</b>（url 不见了、kind 是空的），
     * 因为管理员的下一步通常是「把它改对」。把坏条目悄悄过滤掉，
     * 页面就会显示"这里只有 1 条"，而磁盘上明明有 2 条 —— 改不对也查不出。
     */
    public List<Map<String, Object>> extras() {
        return extrasOf(readWebManifestOrNull(settings.getWebManifest(), null), null);
    }

    /**
     * 全量覆盖「附加下载」列表。
     *
     * <p>为什么是<b>整表覆盖</b>而不是逐条增删改：这份列表是**有序**的（页面上按顺序渲染），
     * 逐条接口在并发下很容易出现"两个人各删一条，结果删了两条不同的"；
     * 而且前端本来就是先把三条都编辑好再点一次保存。整表覆盖没有中间态。
     *
     * @param body       原始请求体：数组本身，或 {@code {"extras":[...]}}；null 视为清空
     * @param operatorId 操作者 userId（审计日志）
     */
    public Map<String, Object> saveExtras(JsonNode body, Long operatorId) {
        // 只接受**显式**的两种形态：数组本身，或 {"extras":[...]}。
        // 刻意不把 null / {} 当成"清空"：清空是破坏性动作，必须由调用方明确写出来
        // （`[]` 或 `{"extras":[]}`）。空 body 就清空的话，一个漏传 body 的客户端
        // 会安静地把下载页上所有附加下载删掉。
        if (body == null || body.isNull()) {
            throw reject("请求体不能为空：清空请传 []，否则传 {extras:[{kind,name,url,size?,sha256?,note?}]}");
        }
        JsonNode list;
        if (body.isArray()) {
            list = body;
        } else if (body.isObject()) {
            if (!body.has("extras")) {
                throw reject("请求体是对象时必须带 extras 字段（清空请传 [] 或 {\"extras\":[]}）");
            }
            list = body.get("extras");
            if (list == null || list.isNull()) {
                throw reject("extras 不能是 null：清空请传 []");
            }
        } else {
            throw reject("请求体必须是数组或对象，收到：" + body.getNodeType());
        }
        if (!list.isArray()) {
            throw reject("extras 必须是数组：[{kind,name,url,size?,sha256?,note?}]");
        }

        Path path = settings.getWebManifest();
        JsonNode manifest = requireWebManifest(path);

        ArrayNode normalized = normalizeExtras(list);
        ObjectNode out = (ObjectNode) manifest.deepCopy();
        // set 而不是 put：extras 已存在时会**留在原位置**（version/files 在前，extras 在后），
        // 不会因为这次写入把文件字段顺序打乱 —— 这份文件是跨语言被读的，
        // 顺序没有语义，但人一眼扫的时候位置变了会以为改了很多。
        out.set("extras", normalized);

        String json;
        try {
            json = objectMapper.writer(MANIFEST_PRETTY_PRINTER).writeValueAsString(out) + "\n";
        } catch (Exception e) {
            throw new IllegalStateException("序列化下载页清单失败：" + rootMessage(e), e);
        }

        String backupName = null;
        try {
            Path dir = path.getParent();
            if (Files.isRegularFile(path)) {
                backupName = nextBackupName(dir, path.getFileName().toString());
                Files.copy(path, dir.resolve(backupName));
            }
            // 与全站写清单同一套：先落临时文件再原子改名。
            // 这份文件正被 nginx 直出，绝不能出现"读到一半的半份 JSON"。
            Path temp = Files.createTempFile(dir, ".latest-", ".json.part");
            try {
                Files.writeString(temp, json, StandardCharsets.UTF_8);
                moveReplacing(temp, path);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("写入下载页清单失败：" + rootMessage(e), e);
        }

        List<Map<String, Object>> saved = extrasOf(out, null);
        log.info("附加下载已保存：operator={} 共 {} 条 [{}]，文件={} backup={}",
                operatorLabel(operatorId), saved.size(),
                saved.stream().map(m -> String.valueOf(m.get("kind"))).collect(Collectors.joining(",")),
                path, backupName);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("extras", saved);
        data.put("count", saved.size());
        data.put("webManifest", path.toString());
        data.put("webManifestFile", fileInfo(path));
        data.put("backupName", backupName);
        data.put("message", saved.isEmpty()
                ? "已清空附加下载（" + path.getFileName() + " 里 extras 为空数组）"
                : "已保存 " + saved.size() + " 条附加下载");
        return data;
    }

    /**
     * 读下载页清单；不存在/不是对象/解析不了都返回 null 并往 {@code warnings} 里说一句。
     *
     * @param warnings 可为 null（不需要告警时）
     */
    private JsonNode readWebManifestOrNull(Path path, List<String> warnings) {
        if (path == null) {
            return null;
        }
        if (!Files.isRegularFile(path)) {
            addWarning(warnings, "下载页清单不存在：" + path
                    + "（「附加下载」要写进这份文件；检查 app.release.web-manifest 配置）");
            return null;
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            JsonNode node = objectMapper.readTree(text);
            if (node == null || !node.isObject()) {
                addWarning(warnings, "下载页清单不是一个 JSON 对象：" + path);
                return null;
            }
            return node;
        } catch (Exception e) {
            addWarning(warnings, "下载页清单解析失败（" + rootMessage(e) + "）：" + path);
            return null;
        }
    }

    /**
     * 写 extras 前必须拿到一份**能理解**的清单。
     *
     * <p>这里刻意比 {@link #readWebManifestOrNull} 严格：读不到就拒绝写。
     * 理由很实在 —— 如果文件不存在还照写，会生成一份只有 {@code {"extras":[...]}} 的
     * 残缺 JSON，下载页随即变成「清单不可用」；如果文件坏了还照写，等于拿一份我们没读懂的内容
     * 覆盖掉它，管理员连原来有什么都找不回来。宁可 400，让人先去看一眼。
     */
    private JsonNode requireWebManifest(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            throw reject("下载页清单不存在：" + path
                    + "。附加下载要写进这份文件，请先确认 app.release.web-manifest 指向正确"
                    + "（或先手工放入一份 latest.json），再保存");
        }
        try {
            JsonNode node = objectMapper.readTree(Files.readString(path, StandardCharsets.UTF_8));
            if (node == null || !node.isObject()) {
                throw reject("下载页清单不是一个 JSON 对象：" + path + "，拒绝覆盖");
            }
            return node;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw reject("下载页清单解析失败（" + rootMessage(e) + "）：" + path
                    + "，拒绝覆盖 —— 先修好这份文件再保存附加下载");
        }
    }

    /** 把清单里的 extras 转成页面要的扁平结构（坏条目也返回，见 {@link #extras()} 的说明）。 */
    static List<Map<String, Object>> extrasOf(JsonNode manifest, List<String> warnings) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (manifest == null) {
            return out;
        }
        JsonNode arr = manifest.get("extras");
        if (arr == null || arr.isNull()) {
            return out;
        }
        if (!arr.isArray()) {
            addWarning(warnings, "下载页清单里的 extras 不是数组，已忽略（页面不会渲染附加下载）");
            return out;
        }
        int index = 0;
        for (JsonNode item : arr) {
            index++;
            if (item == null || !item.isObject()) {
                addWarning(warnings, "extras 第 " + index + " 条不是对象，已忽略");
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("kind", text(item, "kind"));
            row.put("name", text(item, "name"));
            row.put("url", text(item, "url"));
            Long size = longOrNull(item.get("size"));
            row.put("size", size);
            row.put("sizeText", size == null ? "-" : humanSize(size));
            String sha = text(item, "sha256");
            row.put("sha256", sha);
            row.put("sha256Prefix", prefix12(sha));
            row.put("note", text(item, "note"));
            out.add(row);
        }
        return out;
    }

    /**
     * 校验并规范化一条条 extras。
     *
     * <p>校验口径与工单逐条对应，且每条失败都<b>指名第几条、错在哪</b>——
     * 页面上只显示一句话，说不清位置等于让人逐条猜。
     */
    private ArrayNode normalizeExtras(JsonNode list) {
        ArrayNode out = objectMapper.createArrayNode();
        LinkedHashSet<String> kinds = new LinkedHashSet<>();
        int index = 0;
        for (JsonNode item : list) {
            index++;
            if (item == null || !item.isObject()) {
                throw reject("第 " + index + " 条不是对象：需要 {kind,name,url,size?,sha256?,note?}");
            }

            String kind = trimToNull(text(item, "kind"));
            if (kind == null) {
                throw reject("第 " + index + " 条的 kind 不能为空（它是这条附加下载的唯一标识，如 mcp / mcp-wheel）");
            }
            if (kind.length() > MAX_EXTRA_KIND_LENGTH) {
                throw reject("第 " + index + " 条的 kind 太长（" + kind.length() + " 字符，上限 "
                        + MAX_EXTRA_KIND_LENGTH + "）：" + kind);
            }
            if (!kinds.add(kind)) {
                throw reject("kind 重复：" + kind + "（每个 kind 只能有一条，否则前端按 kind 渲染会撞车）");
            }

            String name = trimToNull(text(item, "name"));
            if (name == null) {
                throw reject("第 " + index + " 条（kind=" + kind + "）的 name 不能为空");
            }
            if (name.length() > MAX_EXTRA_NAME_LENGTH) {
                throw reject("第 " + index + " 条的 name 太长（" + name.length() + " 字符，上限 "
                        + MAX_EXTRA_NAME_LENGTH + "）");
            }

            String url = trimToNull(text(item, "url"));
            if (url == null) {
                throw reject("第 " + index + " 条（kind=" + kind + "）的 url 不能为空");
            }
            validateExtraUrl(url, index, kind);

            String sha = trimToNull(text(item, "sha256"));
            if (sha != null) {
                String lower = sha.toLowerCase(Locale.ROOT);
                if (!SHA256_HEX.matcher(lower).matches()) {
                    throw reject("第 " + index + " 条（kind=" + kind + "）的 sha256 不是 64 位十六进制：「"
                            + sha + "」（长度 " + sha.length() + "）");
                }
                sha = lower;
            }

            Long size = longOrNull(item.get("size"));
            if (size == null && item.hasNonNull("size")) {
                throw reject("第 " + index + " 条（kind=" + kind + "）的 size 不是非负整数：「"
                        + item.get("size").asText() + "」");
            }

            String note = trimToNull(text(item, "note"));
            if (note != null && note.length() > MAX_EXTRA_NOTE_LENGTH) {
                throw reject("第 " + index + " 条的 note 太长（" + note.length() + " 字符，上限 "
                        + MAX_EXTRA_NOTE_LENGTH + "）");
            }

            ObjectNode node = out.addObject();
            node.put("kind", kind);
            node.put("name", name);
            node.put("url", url);
            if (size != null) {
                node.put("size", size);
            }
            if (sha != null) {
                node.put("sha256", sha);
            }
            if (note != null) {
                node.put("note", note);
            }
        }
        return out;
    }

    /**
     * url 只接受两种形态：站内 {@code /downloads/} 下的路径，或 {@code http(s)://} 绝对地址。
     *
     * <p>为什么不接受任意站内路径（比如 {@code /api/admin/...}）：这个字段会被下载页直接
     * 渲染成 {@code <a href>}，管理员填错一个值就等于给页面开了一个指向任意接口的链接。
     * 限定在 {@code /downloads/} 下，越权面就收窄到"静态文件目录"。
     *
     * <p>{@code ..} 单独拦一道：{@code /downloads/../../etc/passwd} 形式仍然以
     * {@code /downloads/} 开头，光靠前缀判断是拦不住的。
     */
    private void validateExtraUrl(String url, int index, String kind) {
        String where = "第 " + index + " 条（kind=" + kind + "）的 url";
        if (url.startsWith("/downloads/")) {
            if (url.contains("..")) {
                throw reject(where + " 不能包含 ..（站内路径不能跳出 /downloads/）：「" + url + "」");
            }
            return;
        }
        if (ABSOLUTE_HTTP_URL.matcher(url).matches()) {
            return;
        }
        throw reject(where + " 必须是 /downloads/ 开头的站内路径或 http(s):// 绝对地址，收到：「"
                + url + "」");
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 数字或数字字符串 → 非负 long；不合法返回 null（调用方用 {@code hasNonNull} 区分"没给"和"给错了"）。 */
    private static Long longOrNull(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            long value = node.asLong();
            return value < 0 ? null : value;
        }
        if (node.isFloatingPointNumber()) {
            double value = node.asDouble();
            if (value < 0 || value != Math.floor(value) || value > Long.MAX_VALUE) {
                return null;
            }
            return (long) value;
        }
        if (node.isTextual()) {
            String raw = node.asText().trim();
            if (raw.isEmpty()) {
                return null;
            }
            try {
                long value = Long.parseLong(raw);
                return value < 0 ? null : value;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static void addWarning(List<String> warnings, String message) {
        if (warnings != null) {
            warnings.add(message);
        }
    }

    // ==================================================================
    // dist 目录扫描
    // ==================================================================

    /** dist 里的包列表，按最后修改时间倒序（最新在前）。 */
    private List<ReleasePackageView> listPackages(List<String> warnings) {
        Path dist = settings.getDistDir();
        List<Path> files;
        try (Stream<Path> stream = Files.list(dist)) {
            files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> kindOf(p.getFileName().toString()) != null)
                    .collect(Collectors.toList());
        } catch (IOException e) {
            warnings.add("读取发布目录失败：" + rootMessage(e));
            return List.of();
        }
        files.sort(Comparator.comparingLong(ReleaseService::lastModifiedMillis).reversed());

        List<ReleasePackageView> out = new ArrayList<>(files.size());
        for (Path file : files) {
            String name = file.getFileName().toString();
            String kind = kindOf(name);
            String sidecar = readSidecarHash(file);
            String prefix;
            String source;
            if (sidecar != null) {
                // 优先用打包时落盘的 .sha256：读 64 个字符，不用把 255MB 再扫一遍
                prefix = prefix12(sidecar);
                source = "sidecar";
            } else {
                String computed = cachedSha256(file);
                prefix = computed == null ? "-" : prefix12(computed);
                source = computed == null ? "unavailable" : "computed";
                if (computed != null) {
                    warnings.add("缺少 " + name + SHA256_SUFFIX + "（已现场计算，列表略慢）");
                }
            }
            long size = sizeOf(file);
            out.add(new ReleasePackageView(name, kind, versionOf(name), size, humanSize(size),
                    isoTime(lastModifiedMillis(file)), prefix, source));
        }
        return out;
    }

    private String latestVersionOfKind(String kind) {
        ReleasePackageView latest = firstOfKind(listPackages(new ArrayList<>()), kind);
        return latest == null ? null : latest.version();
    }

    private static ReleasePackageView firstOfKind(List<ReleasePackageView> packages, String kind) {
        for (ReleasePackageView p : packages) {
            if (kind.equals(p.kind())) {
                return p;
            }
        }
        return null;
    }

    private static String kindOf(String fileName) {
        if (APP_PACKAGE.matcher(fileName).matches()) {
            return KIND_APP;
        }
        if (RUNTIME_PACKAGE.matcher(fileName).matches()) {
            return KIND_RUNTIME;
        }
        return null;
    }

    private static String versionOf(String fileName) {
        Matcher app = APP_PACKAGE.matcher(fileName);
        if (app.matches()) {
            return app.group(1);
        }
        Matcher runtime = RUNTIME_PACKAGE.matcher(fileName);
        return runtime.matches() ? runtime.group(1) : null;
    }

    // ==================================================================
    // zip 读取与校验
    // ==================================================================

    /**
     * 从 zip 里读出某个元数据 json。
     *
     * <p>"能当 zip 打开"这条判据就在这里：{@link ZipFile} 构造时会校验中央目录，
     * 一个把后缀改成 .zip 的文本文件会在这里抛 {@link ZipException}。
     * 不存在对应条目 / 内容不是合法 json / 体积异常大，都给出各自不同的原因 ——
     * 页面上要能看出到底是哪一步不对。
     */
    private JsonNode readPackagedJson(Path zip, String displayName, String entrySuffix) {
        try (ZipFile zipFile = new ZipFile(zip.toFile())) {
            ZipEntry target = null;
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String entryName = entry.getName().replace('\\', '/');
                if (entryName.equals(entrySuffix) || entryName.endsWith("/" + entrySuffix)) {
                    target = entry;
                    break;
                }
            }
            if (target == null) {
                throw reject(displayName + " 不是合法的发布包：包内缺少 " + entrySuffix
                        + "（App 包要有 app/app-info.json，Runtime 包要有 runtime.json）");
            }
            if (target.getSize() > MAX_METADATA_BYTES) {
                throw reject(displayName + " 里的 " + entrySuffix + " 异常大（" + humanSize(target.getSize())
                        + "），拒绝解析");
            }
            byte[] bytes;
            try (InputStream in = zipFile.getInputStream(target)) {
                bytes = in.readNBytes((int) MAX_METADATA_BYTES + 1);
            }
            if (bytes.length > MAX_METADATA_BYTES) {
                throw reject(displayName + " 里的 " + entrySuffix + " 超过 " + humanSize(MAX_METADATA_BYTES) + "，拒绝解析");
            }
            JsonNode node;
            try {
                node = objectMapper.readTree(new String(bytes, StandardCharsets.UTF_8));
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                // 包能打开、条目也在，但内容不是合法 JSON —— 与"不是 zip"是两回事，要分开说
                throw reject(displayName + " 里的 " + entrySuffix + " 不是合法 JSON："
                        + rootMessage(e));
            }
            if (node == null || !node.isObject()) {
                throw reject(displayName + " 里的 " + entrySuffix + " 不是一个 JSON 对象");
            }
            return node;
        } catch (ZipException e) {
            throw reject(displayName + " 不是有效的 zip 包（" + rootMessage(e)
                    + "）：请用打包脚本重新生成，不要直接改文件后缀");
        } catch (IOException e) {
            throw new IllegalStateException("读取 " + displayName + " 失败：" + rootMessage(e), e);
        }
    }

    // ==================================================================
    // 小工具
    // ==================================================================

    private Map<String, Object> limits() {
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maxAppSizeMb", settings.getMaxAppSizeMb());
        limits.put("maxRuntimeSizeMb", settings.getMaxRuntimeSizeMb());
        // T145-B：把"包名长什么样"也下发给页面，让前端能在**发请求之前**就拦住拖错框的包。
        //
        // 为什么从这里下发，而不是前端另写一份正则：包名规范是**服务端**的事
        // （APP_PACKAGE / RUNTIME_PACKAGE 决定了 upload 是接受还是 400）。前端再抄一遍
        // 就是两处口径，改一处忘一处 → 页面放行、服务端拒绝（或反过来），
        // 而这是真要发出去的安装包。pattern() 取的就是上面那两个常量的原文，
        // 所以「正则只有一份」不是靠自觉，是靠这里没有第二份。
        //
        // 页面拿到之前（overview 还没加载完/接口挂了）会退回前端同名兜底常量，
        // 那份兜底只在"没拿到服务端口径"时用，拿到就立刻以服务端为准。
        Map<String, Object> patterns = new LinkedHashMap<>();
        patterns.put("app", APP_PACKAGE.pattern());
        patterns.put("runtime", RUNTIME_PACKAGE.pattern());
        limits.put("patterns", patterns);
        return limits;
    }

    private Map<String, Object> fileInfo(Path path) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", path.getFileName().toString());
        long size = sizeOf(path);
        info.put("size", size);
        info.put("sizeText", humanSize(size));
        long mtime = lastModifiedMillis(path);
        info.put("lastModified", isoTime(mtime));
        return info;
    }

    private static long sizeOf(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return -1;
        }
    }

    private static long lastModifiedMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static String isoTime(long millis) {
        if (millis <= 0) {
            return null;
        }
        return OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.systemDefault())
                .format(ISO_OFFSET);
    }

    /** {@code "310.5 KB"} 这种人读的大小。 */
    static String humanSize(long bytes) {
        if (bytes < 0) {
            return "-";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }

    static String prefix12(String sha256) {
        if (sha256 == null) {
            return "-";
        }
        return sha256.length() <= 12 ? sha256 : sha256.substring(0, 12);
    }

    /** 语义化版本比较：{@code 1.2.10 > 1.2.9}（按数字比，不是按字符串比）。 */
    static int compareVersions(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int x = i < a.length ? parseIntOrZero(a[i]) : 0;
            int y = i < b.length ? parseIntOrZero(b[i]) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        return 0;
    }

    private static int parseIntOrZero(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.asText();
    }

    private static String requireField(JsonNode node, String field, String where) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(where + " 缺少必填字段 " + field);
        }
        return value.trim();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static List<String> notesOf(JsonNode manifest) {
        List<String> notes = new ArrayList<>();
        if (manifest == null) {
            return notes;
        }
        JsonNode node = manifest.get("notes");
        if (node == null || !node.isArray()) {
            return notes;
        }
        for (JsonNode item : node) {
            String value = item.asText("");
            if (!value.isBlank()) {
                notes.add(value);
            }
        }
        return notes;
    }

    private static String baseName(String raw) {
        if (raw == null) {
            return "";
        }
        String name = raw.trim().replace('\\', '/');
        int idx = name.lastIndexOf('/');
        return idx >= 0 ? name.substring(idx + 1) : name;
    }

    private static Path sidecarOf(Path zip) {
        return Paths.get(zip.toString() + SHA256_SUFFIX);
    }

    private static String readSidecarHash(Path zip) {
        Path sidecar = sidecarOf(zip);
        if (!Files.isRegularFile(sidecar)) {
            return null;
        }
        try {
            String content = Files.readString(sidecar, StandardCharsets.UTF_8).trim();
            if (content.isEmpty()) {
                return null;
            }
            String first = content.split("\\s+")[0].toLowerCase(Locale.ROOT);
            return SHA256_HEX.matcher(first).matches() ? first : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeSidecar(Path zip, String sha256) throws IOException {
        // 格式与 Get-FileHash/sha256sum -b 落盘的一致：`<hash> *<文件名>`
        Files.writeString(sidecarOf(zip), sha256 + " *" + zip.getFileName() + System.lineSeparator(),
                StandardCharsets.UTF_8);
    }

    private void compareWithSidecar(Path zip, String actual, List<String> warnings) {
        Path sidecar = sidecarOf(zip);
        if (!Files.isRegularFile(sidecar)) {
            warnings.add("缺少 " + sidecar.getFileName() + "（清单已按现场计算结果写入）");
            return;
        }
        String recorded = readSidecarHash(zip);
        if (recorded == null) {
            warnings.add(sidecar.getFileName() + " 内容不是合法 sha256，已忽略");
            return;
        }
        if (!recorded.equals(actual)) {
            warnings.add(sidecar.getFileName() + " 与实际文件不一致（记录 " + prefix12(recorded)
                    + "… / 实际 " + prefix12(actual) + "…），已在清单里写入实际值");
        }
    }

    private String nextBackupName(Path dist) {
        return nextBackupName(dist, MANIFEST_NAME);
    }

    /** 同上，但备份名前缀可指定（T243：下载页清单叫 latest.json，不能也备份成 version.json.bak-*）。 */
    private String nextBackupName(Path dir, String fileName) {
        String stamp = OffsetDateTime.now().format(BACKUP_STAMP);
        String candidate = fileName + ".bak-" + stamp;
        int seq = 1;
        while (Files.exists(dir.resolve(candidate))) {
            candidate = fileName + ".bak-" + stamp + "-" + seq++;
        }
        return candidate;
    }

    /** 同目录内的原子改名；文件系统不支持时退化为普通替换（并留一行日志）。 */
    private static void moveReplacing(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
            log.warn("文件系统不支持原子改名，退化为普通替换：{} -> {}", from.getFileName(), to.getFileName());
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String cachedSha256(Path file) {
        String key = file.toAbsolutePath().toString();
        long size = sizeOf(file);
        long mtime = lastModifiedMillis(file);
        HashCacheEntry hit = hashCache.get(key);
        if (hit != null && hit.size() == size && hit.mtime() == mtime) {
            return hit.hash();
        }
        try {
            String hash = sha256(file);
            hashCache.put(key, new HashCacheEntry(size, mtime, hash));
            return hash;
        } catch (IOException e) {
            log.warn("计算 sha256 失败：{}，原因：{}", file, e.toString());
            return null;
        }
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest = newDigest();
        byte[] buffer = new byte[1 << 20];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return toHex(digest.digest());
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 不支持 SHA-256", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String operatorLabel(Long operatorId) {
        return operatorId == null ? "unknown" : String.valueOf(operatorId);
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current.getCause() != null && current.getCause() != current && depth++ < 10) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private IllegalArgumentException reject(String message) {
        log.warn("发布管理操作被拒绝：{}", message);
        return new IllegalArgumentException(message);
    }

    /** 去重但保序：同一个原因（例如两次扫目录都发现缺 .sha256）只提示一次。 */
    private static List<String> dedupe(List<String> messages) {
        return new ArrayList<>(new LinkedHashSet<>(messages));
    }

    /** sha256 缓存项：命中条件是 path + size + mtime 都没变。 */
    private record HashCacheEntry(long size, long mtime, String hash) {
    }

    /**
     * version.json 的排版：2 空格缩进、{@code "key": value}（冒号后一个空格）。
     *
     * <p>Jackson 默认的 {@code DefaultPrettyPrinter} 输出的是 {@code "key" : value} ——
     * 合法但和现有清单文件长得不一样，人一对比就以为"多了个空格也算改过"。
     * 这里只改这一个分隔符，缩进仍交给默认实现。
     */
    private static final class ManifestPrettyPrinter extends DefaultPrettyPrinter {

        private static final long serialVersionUID = 1L;

        ManifestPrettyPrinter() {
            indentObjectsWith(new DefaultIndenter("  ", "\n"));
            indentArraysWith(new DefaultIndenter("  ", "\n"));
        }

        @Override
        public DefaultPrettyPrinter createInstance() {
            return new ManifestPrettyPrinter();
        }

        @Override
        public void writeObjectFieldValueSeparator(JsonGenerator generator) throws IOException {
            generator.writeRaw(": ");
        }
    }

    private static final ManifestPrettyPrinter MANIFEST_PRETTY_PRINTER = new ManifestPrettyPrinter();
}

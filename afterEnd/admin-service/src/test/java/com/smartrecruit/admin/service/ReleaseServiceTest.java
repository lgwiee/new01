package com.smartrecruit.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.config.ReleaseSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T128 发布管理的校验与清单逻辑（不依赖 Spring、不碰真实 dist）。
 *
 * <p><b>为什么全部用 {@link TempDir}，一个字节都不写 {@code E:\TSG-UserTool\dist}</b>：
 * 那个目录里是<b>真在分发</b>的安装包，测试代码哪怕只是"顺手覆盖一个同名文件"，
 * 也会让客户端拿到一份 sha256 对不上的包。dist 目录本来就是配置项
 * （{@code app.release.dist-dir}），测试里指到临时目录即可 —— 这也顺带证明了
 * "目录能从配置注入"不是嘴上说说。
 *
 * <p>覆盖的断言，对应工单验收第 1/3/4 条：
 * <ul>
 *   <li>改后缀的文本 → 拒绝，且原因里明说"不是有效的 zip"；</li>
 *   <li>缺元数据 / 文件名与包内版本不一致 → 各自不同的原因；</li>
 *   <li>版本降级 → 默认拒绝；带 allowDowngrade 才放行；</li>
 *   <li>重建清单 → 旧 notes 不丢、新的在前、备份文件生成、sha256 与文件一致。</li>
 * </ul>
 */
class ReleaseServiceTest {

    /**
     * 下载页清单（{@code latest.json}）的真实形状：顶层 version/minRuntime/recommended +
     * files[]（含 setup 推荐位）+ extras[]。T243 的写入必须只碰 extras，
     * 其余字段逐字保留 —— 这份文件是下载页唯一的数据来源。
     */
    private static final String WEB_MANIFEST_BASE = "{\n"
            + "  \"version\": \"1.3.5\",\n"
            + "  \"minRuntime\": \"1.2.2\",\n"
            + "  \"recommended\": \"setup\",\n"
            + "  \"files\": [\n"
            + "    {\"kind\": \"app\", \"name\": \"a.zip\", \"url\": \"/downloads/a.zip\","
            + " \"size\": 387994, \"sha256\": \"a7e27a8c12992bee1d9b815ddf666d94691bc1f47f00c8b51c920a4fbd365950\"}\n"
            + "  ],\n"
            + "  \"extras\": []\n"
            + "}\n";

    @TempDir
    Path dist;

    private ReleaseService service;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        // maxApp=20MB / maxRuntime=400MB —— 与 application.yaml 一致。
        // T243：web-manifest 显式指到临时目录里的 latest.json —— 绝不能落到
        // E:\ds\downloads\latest.json（那份文件正被 8088 直出给用户下载页）。
        service = new ReleaseService(
                new ReleaseSettings(dist.toString(), 20, 400, dist.resolve("latest.json").toString()),
                new ObjectMapper());
    }

    // ── 1. 假 zip ────────────────────────────────────────────────────

    @Test
    @DisplayName("改后缀的文本：拒绝，原因写明不是有效 zip")
    void fakeZipIsRejected() throws IOException {
        MockMultipartFile fake = new MockMultipartFile("file",
                "TSG-UserTool-App-9.9.9.zip", "application/zip",
                "this is just a text file, not a zip".getBytes(StandardCharsets.UTF_8));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.upload(fake, "app", false, 54L));
        assertTrue(e.getMessage().contains("不是有效的 zip"), "实际原因：" + e.getMessage());
        assertTrue(packageFiles().isEmpty(), "被拒绝的包不能出现在 dist 里");
    }

    // ── 2. 元数据缺失 ────────────────────────────────────────────────

    @Test
    @DisplayName("App 包内没有 app/app-info.json：拒绝并指名缺哪个文件")
    void appPackageWithoutAppInfoIsRejected() throws IOException {
        byte[] bytes = zipOf(Map.of("readme.txt", "nothing here"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.upload(new MockMultipartFile("file", "TSG-UserTool-App-1.2.5.zip",
                        "application/zip", bytes), "app", false, 54L));
        assertTrue(e.getMessage().contains("app/app-info.json"), "实际原因：" + e.getMessage());
    }

    @Test
    @DisplayName("Runtime 包内没有 runtime.json：同样拒绝（不因为是 Runtime 就放松）")
    void runtimePackageWithoutRuntimeJsonIsRejected() throws IOException {
        byte[] bytes = zipOf(Map.of("app/app-info.json", appInfo("1.2.5", "1.2.2")));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.upload(new MockMultipartFile("file", "TSG-UserTool-Runtime-1.2.3.zip",
                        "application/zip", bytes), "runtime", false, 54L));
        assertTrue(e.getMessage().contains("runtime.json"), "实际原因：" + e.getMessage());
    }

    @Test
    @DisplayName("文件名与包内版本不一致：拒绝（否则清单会指向错的版本）")
    void appVersionMustMatchFileName() throws IOException {
        byte[] bytes = zipOf(Map.of("app/app-info.json", appInfo("1.2.0", "1.2.2")));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.upload(new MockMultipartFile("file", "TSG-UserTool-App-1.2.5.zip",
                        "application/zip", bytes), "app", false, 54L));
        assertTrue(e.getMessage().contains("包内版本与文件名不一致"), "实际原因：" + e.getMessage());
    }

    @Test
    @DisplayName("文件名不合规范：拒绝，并把规范写出来")
    void badFileNameIsRejected() throws IOException {
        byte[] bytes = zipOf(Map.of("app/app-info.json", appInfo("1.2.5", "1.2.2")));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.upload(new MockMultipartFile("file", "app-1.2.5.zip",
                        "application/zip", bytes), "app", false, 54L));
        assertTrue(e.getMessage().contains("TSG-UserTool-App-<主>.<次>.<修订>.zip"),
                "实际原因：" + e.getMessage());
    }

    @Test
    @DisplayName("kind 写错：拒绝（不接受空值 / 大小写以外的第三种值）")
    void unknownKindIsRejected() throws IOException {
        byte[] bytes = zipOf(Map.of("app/app-info.json", appInfo("1.2.5", "1.2.2")));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.upload(new MockMultipartFile("file", "TSG-UserTool-App-1.2.5.zip",
                        "application/zip", bytes), "patch", false, 54L));
        assertTrue(e.getMessage().contains("kind 只能是 app 或 runtime"), "实际原因：" + e.getMessage());
    }

    // ── 3. 版本单调性 ────────────────────────────────────────────────

    @Test
    @DisplayName("版本降级：默认拒绝；带 allowDowngrade 才放行")
    void downgradeNeedsExplicitFlag() throws IOException {
        seedApp("1.2.4");

        MockMultipartFile older = new MockMultipartFile("file", "TSG-UserTool-App-1.2.3.zip",
                "application/zip", zipOf(Map.of("app/app-info.json", appInfo("1.2.3", "1.2.2"))));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.upload(older, "app", false, 54L));
        assertTrue(e.getMessage().contains("版本降级被拒绝"), "实际原因：" + e.getMessage());
        assertFalse(Files.exists(dist.resolve("TSG-UserTool-App-1.2.3.zip")), "拒绝后不能落盘");

        Map<String, Object> ok = service.upload(older, "app", true, 54L);
        assertEquals("1.2.3", ok.get("version"));
        assertTrue(Files.exists(dist.resolve("TSG-UserTool-App-1.2.3.zip")));
        assertTrue(join(ok.get("warnings")).contains("allowDowngrade"), "应留一条「已按降级放行」的提示");
    }

    @Test
    @DisplayName("同版本号覆盖：内容变了要备份旧包 + 明说客户端可能不重下")
    void sameVersionWithNewContentIsBackedUp() throws IOException {
        seedApp("1.2.4");
        Path original = dist.resolve("TSG-UserTool-App-1.2.4.zip");
        byte[] firstBytes = Files.readAllBytes(original);

        // 同版本、不同内容（多一个字段 → 字节不同 → sha256 不同）
        String richer = "{\"version\":\"1.2.4\",\"minRuntime\":\"1.2.2\",\"api_version\":\"2.5.1\"}";
        Map<String, Object> res = service.upload(new MockMultipartFile("file",
                "TSG-UserTool-App-1.2.4.zip", "application/zip",
                zipOf(Map.of("app/app-info.json", richer))), "app", false, 54L);

        assertEquals(Boolean.TRUE, res.get("replaced"));
        String backup = String.valueOf(res.get("backupName"));
        assertTrue(backup.startsWith("TSG-UserTool-App-1.2.4.zip.bak-"), "备份名：" + backup);
        assertTrue(Files.exists(dist.resolve(backup)), "旧包必须真的备份出来");
        assertArrayEqualsBytes(firstBytes, Files.readAllBytes(dist.resolve(backup)));
        assertTrue(join(res.get("warnings")).contains("同版本覆盖"), "应提示客户端可能不会重下");
    }

    // ── 3b. 同内容短路 / 覆盖备份 / 失败清理（T129） ──────────────────

    @Test
    @DisplayName("同内容重传：unchanged=true、不写盘、不备份、dist 里那个文件连 mtime 都不变")
    void identicalContentIsSkippedWithoutWriting() throws IOException {
        seedApp("1.2.4");
        Path target = dist.resolve("TSG-UserTool-App-1.2.4.zip");
        byte[] original = Files.readAllBytes(target);
        long mtimeBefore = Files.getLastModifiedTime(target).toMillis();
        String hashBefore = sha256(target);

        // 原样重传同一份字节 —— 这正是之前会 500 的场景
        Map<String, Object> res = service.upload(new MockMultipartFile("file",
                "TSG-UserTool-App-1.2.4.zip", "application/zip", original), "app", false, 54L);

        assertEquals(Boolean.TRUE, res.get("unchanged"), "同内容必须短路");
        assertEquals(Boolean.FALSE, res.get("written"), "短路就不能写盘");
        assertEquals(Boolean.TRUE, res.get("replaced"), "同名包确实已存在");
        assertNull(res.get("backupName"), "内容没变不该备份");
        assertTrue(String.valueOf(res.get("message")).contains("内容一致，已跳过写入"),
                "回给页面的话：" + res.get("message"));
        assertEquals(hashBefore, res.get("sha256"));

        // 硬断言：文件本身一个字节都没动，mtime 也没被碰
        assertArrayEqualsBytes(original, Files.readAllBytes(target));
        assertEquals(hashBefore, sha256(target));
        assertEquals(mtimeBefore, Files.getLastModifiedTime(target).toMillis(), "没写盘就不该改 mtime");
        assertTrue(partFiles().isEmpty(), "临时文件必须清掉，残留：" + partFiles());
        assertTrue(packageFiles().stream().noneMatch(n -> n.contains(".bak-")),
                "同内容不该产生任何备份，实际：" + packageFiles());
    }

    @Test
    @DisplayName("内容变了才覆盖：旧 zip + 旧 .sha256 一起备份，新指纹 = 上传内容")
    void changedContentReplacesAndBacksUpBothZipAndSidecar() throws IOException {
        seedApp("1.2.4");
        Path target = dist.resolve("TSG-UserTool-App-1.2.4.zip");
        byte[] oldBytes = Files.readAllBytes(target);
        String oldHash = sha256(target);

        String richer = "{\"version\":\"1.2.4\",\"minRuntime\":\"1.2.2\",\"api_version\":\"2.5.1\"}";
        byte[] uploaded = zipOf(Map.of("app/app-info.json", richer));
        Map<String, Object> res = service.upload(new MockMultipartFile("file",
                "TSG-UserTool-App-1.2.4.zip", "application/zip", uploaded), "app", false, 54L);

        assertEquals(Boolean.FALSE, res.get("unchanged"));
        assertEquals(Boolean.TRUE, res.get("written"));
        assertEquals(Boolean.TRUE, res.get("replaced"));

        String backup = String.valueOf(res.get("backupName"));
        assertTrue(backup.startsWith("TSG-UserTool-App-1.2.4.zip.bak-"), "备份名：" + backup);
        assertArrayEqualsBytes(oldBytes, Files.readAllBytes(dist.resolve(backup)), "旧包要原样备份出来");
        assertEquals(oldHash + " *TSG-UserTool-App-1.2.4.zip",
                Files.readString(dist.resolve(backup + ".sha256"), StandardCharsets.UTF_8).trim(),
                "旧指纹也要跟着备份");

        // 落盘的必须是刚传上来的那份字节，指纹与之一致
        assertArrayEqualsBytes(uploaded, Files.readAllBytes(target));
        assertEquals(sha256(target), res.get("sha256"));
        assertTrue(Files.readString(dist.resolve("TSG-UserTool-App-1.2.4.zip.sha256"), StandardCharsets.UTF_8)
                .startsWith(sha256(target) + " *"), "副文件要刷成新指纹");
        assertTrue(partFiles().isEmpty(), "临时文件必须清掉，残留：" + partFiles());
    }

    @Test
    @DisplayName("写不进去（同名是目录）：500 人话 + .part 不残留，原目录不动")
    void writeFailureLeavesNoPartFile() throws IOException {
        seedApp("1.2.4");
        // 造一个"写不进去"的目标：同名路径是个非空目录 —— 任何平台上的 move 都会失败
        Path blocker = dist.resolve("TSG-UserTool-App-1.2.4.zip");
        Files.deleteIfExists(blocker);
        Files.deleteIfExists(dist.resolve("TSG-UserTool-App-1.2.4.zip.sha256"));
        Files.createDirectory(blocker);
        Files.writeString(blocker.resolve("keep.txt"), "in the way", StandardCharsets.UTF_8);

        byte[] bytes = zipOf(Map.of("app/app-info.json", appInfo("1.2.4", "1.2.2")));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.upload(new MockMultipartFile("file", "TSG-UserTool-App-1.2.4.zip",
                        "application/zip", bytes), "app", false, 54L));

        assertTrue(e.getMessage().startsWith("写入发布目录失败"), "原因要说清是哪一步，实际：" + e.getMessage());
        assertTrue(Files.isDirectory(blocker), "失败时不能把挡路的目录弄坏");
        assertTrue(Files.exists(blocker.resolve("keep.txt")));
        assertTrue(partFiles().isEmpty(), "失败后 .part 必须清掉，残留：" + partFiles());
    }

    @Test
    @DisplayName("目标只读 + 同内容：短路生效，一次都不去碰那个只读文件（T129 的根因场景）")
    void readOnlyTargetWithIdenticalContentIsSkipped() throws IOException {
        seedApp("1.2.5");
        Path target = dist.resolve("TSG-UserTool-App-1.2.5.zip");
        byte[] original = Files.readAllBytes(target);
        if (!target.toFile().setWritable(false)) {
            // 文件系统不支持改只读位时，这条断言没法成立，跳过而不是算通过
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "当前文件系统不支持设置只读位");
        }
        try {
            // 只读位会拦住"覆盖已存在的文件"，却拦不住改名 —— 所以唯一的解法就是别去写它
            Map<String, Object> res = service.upload(new MockMultipartFile("file",
                    "TSG-UserTool-App-1.2.5.zip", "application/zip", original), "app", false, 54L);
            assertEquals(Boolean.TRUE, res.get("unchanged"), "同内容必须短路，不能去覆盖只读文件");
            assertArrayEqualsBytes(original, Files.readAllBytes(target));
            assertTrue(partFiles().isEmpty(), "残留：" + partFiles());
        } finally {
            assertTrue(target.toFile().setWritable(true), "测试收尾必须把只读位放回去");
        }
    }

    // ── 4. 落盘与指纹 ────────────────────────────────────────────────

    @Test
    @DisplayName("上传成功：sha256 与文件一致、.sha256 副文件落盘、不留临时文件")
    void uploadWritesSidecarAndLeavesNoTempFile() throws IOException {
        Map<String, Object> res = service.upload(new MockMultipartFile("file",
                "TSG-UserTool-App-1.2.5.zip", "application/zip",
                zipOf(Map.of("app/app-info.json", appInfo("1.2.5", "1.2.2")))), "app", false, 54L);

        Path written = dist.resolve("TSG-UserTool-App-1.2.5.zip");
        String expected = sha256(written);
        assertEquals(expected, res.get("sha256"));
        assertEquals(expected.substring(0, 12), res.get("sha256Prefix"));
        assertEquals(Boolean.FALSE, res.get("replaced"));
        assertNull(res.get("backupName"));

        String sidecar = Files.readString(dist.resolve("TSG-UserTool-App-1.2.5.zip.sha256"),
                StandardCharsets.UTF_8);
        assertTrue(sidecar.startsWith(expected + " *TSG-UserTool-App-1.2.5.zip"), "副文件内容：" + sidecar);

        List<String> temps = listing().stream()
                .map(p -> p.getFileName().toString())
                .filter(n -> n.startsWith(".upload-"))
                .collect(Collectors.toList());
        assertTrue(temps.isEmpty(), "临时文件必须清掉，实际残留：" + temps);
    }

    @Test
    @DisplayName("App 包超过 20MB 上限：拒绝，并给出实际大小")
    void appOverSizeLimitIsRejected() throws IOException {
        // 20MB 随机字节压不动，zip 体积仍是 ~20MB，超过上限
        byte[] big = new byte[21 * 1024 * 1024];
        new Random(128).nextBytes(big);
        byte[] zip = zipOfBinary(Map.of("app/app-info.json", appInfo("1.2.5", "1.2.2").getBytes(StandardCharsets.UTF_8),
                "payload.bin", big));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.upload(new MockMultipartFile("file", "TSG-UserTool-App-1.2.5.zip",
                        "application/zip", zip), "app", false, 54L));
        assertTrue(e.getMessage().contains("包太大"), "实际原因：" + e.getMessage());
        assertTrue(e.getMessage().contains("20 MB"), "实际原因：" + e.getMessage());
    }

    // ── 5. 重建清单 ─────────────────────────────────────────────────

    @Test
    @DisplayName("重建清单：版本的取自包内、旧 notes 不丢、新的在前、备份生成")
    void rebuildManifestMergesNotesAndBacksUp() throws IOException {
        seedApp("1.2.4");
        seedRuntime("1.2.2");
        Path manifest = dist.resolve("version.json");
        String oldJson = "{\"schema\":1,\"product\":\"TSG-UserTool\",\"version\":\"1.2.3\","
                + "\"channel\":\"beta\",\"minRuntime\":\"1.2.2\",\"runtimeSha256\":\"stale\","
                + "\"appSha256\":\"stale\",\"appSize\":1,\"built_at\":\"2026-10-01T00:00:00+08:00\","
                + "\"api_version\":\"2.5.0\",\"notes\":[\"old-1\",\"old-2\"]}";
        Files.writeString(manifest, oldJson, StandardCharsets.UTF_8);

        Map<String, Object> res = service.rebuildManifest("T128 验收：本次改了什么", 54L);

        String backup = String.valueOf(res.get("backupName"));
        assertTrue(backup.matches("version\\.json\\.bak-\\d{14}"), "备份名格式：" + backup);
        assertEquals(oldJson, Files.readString(dist.resolve(backup), StandardCharsets.UTF_8),
                "备份必须是原文，一个字节都不能动");

        JsonNode written = mapper.readTree(Files.readString(manifest, StandardCharsets.UTF_8));
        assertEquals("1.2.4", written.path("version").asText(), "版本取包内 app-info，不是旧清单");
        assertEquals("1.2.2", written.path("minRuntime").asText());
        assertEquals("beta", written.path("channel").asText(), "channel 要沿用旧清单");
        assertEquals("2.5.0", written.path("api_version").asText(), "api_version 要沿用旧清单");
        assertEquals(sha256(dist.resolve("TSG-UserTool-App-1.2.4.zip")), written.path("appSha256").asText());
        assertEquals(sha256(dist.resolve("TSG-UserTool-Runtime-1.2.2.zip")), written.path("runtimeSha256").asText());

        List<String> notes = new ArrayList<>();
        written.path("notes").forEach(n -> notes.add(n.asText()));
        assertEquals(4, notes.size(), "2 条新的 + 2 条旧的，实际：" + notes);
        assertEquals("T128 验收：本次改了什么", notes.get(0));
        assertTrue(notes.get(1).startsWith("发布 1.2.4：App TSG-UserTool-App-1.2.4.zip"), notes.get(1));
        assertEquals(List.of("old-1", "old-2"), notes.subList(2, 4));

        // 排版也要能对得上：2 空格缩进 + "key": value（不是 Jackson 默认的 "key" : value）
        String text = Files.readString(manifest, StandardCharsets.UTF_8);
        assertTrue(text.contains("\n  \"version\": \"1.2.4\","), "实际前几行：\n" + text.lines().limit(4).collect(Collectors.joining("\n")));

        // built_at 必须和脚本一个形状（秒级 + 时区偏移，不带小数秒）—— 这份文件是跨语言读的
        String builtAt = written.path("built_at").asText();
        assertTrue(builtAt.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}[+-]\\d{2}:\\d{2}"),
                "built_at 格式不对：" + builtAt);
    }

    @Test
    @DisplayName("重建清单：notes 重复不叠加（与脚本 Select-Object -Unique 同口径）")
    void rebuildManifestDeduplicatesNotes() throws IOException {
        seedApp("1.2.4");
        seedRuntime("1.2.2");
        String same = "T128 重复说明";
        Files.writeString(dist.resolve("version.json"),
                "{\"notes\":[\"" + same + "\"]}", StandardCharsets.UTF_8);

        service.rebuildManifest(same, 54L);
        service.rebuildManifest(same, 54L);

        JsonNode written = mapper.readTree(Files.readString(dist.resolve("version.json"), StandardCharsets.UTF_8));
        List<String> notes = new ArrayList<>();
        written.path("notes").forEach(n -> notes.add(n.asText()));
        long occurrences = notes.stream().filter(same::equals).count();
        assertEquals(1, occurrences, "同一条 notes 只能出现一次，实际：" + notes);
    }

    @Test
    @DisplayName("重建清单：只有 App 没有 Runtime → 拒绝，不写半份清单")
    void rebuildManifestRequiresRuntime() throws IOException {
        seedApp("1.2.4");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.rebuildManifest(null, 54L));
        assertTrue(e.getMessage().contains("Runtime"), "实际原因：" + e.getMessage());
        assertFalse(Files.exists(dist.resolve("version.json")), "失败时不该留下清单");
    }

    @Test
    @DisplayName("重建清单：旧清单存在但坏了 → 不阻断，但要点明 notes 没法继承")
    void rebuildManifestSurvivesBrokenOldManifest() throws IOException {
        seedApp("1.2.4");
        seedRuntime("1.2.2");
        Files.writeString(dist.resolve("version.json"), "{ broken json", StandardCharsets.UTF_8);

        Map<String, Object> res = service.rebuildManifest(null, 54L);
        assertTrue(join(res.get("warnings")).contains("解析失败"), "实际告警：" + res.get("warnings"));
        JsonNode written = mapper.readTree(Files.readString(dist.resolve("version.json"), StandardCharsets.UTF_8));
        assertEquals("1.2.4", written.path("version").asText());
        // 坏清单也照样备份，别让人连"坏在哪"都查不到
        assertTrue(Files.exists(dist.resolve(String.valueOf(res.get("backupName")))));
    }

    // ── 6. 概览 ─────────────────────────────────────────────────────

    @Test
    @DisplayName("概览：列出包、最新包按修改时间取、minRuntime 与最新 Runtime 不一致要告警")
    void overviewListsPackagesAndWarnsOnMinRuntimeMismatch() throws IOException {
        seedApp("1.2.3");
        seedApp("1.2.4");
        seedRuntime("1.2.2");
        Files.writeString(dist.resolve("version.json"),
                "{\"version\":\"1.2.4\",\"minRuntime\":\"1.2.1\",\"appSha256\":\"x\",\"runtimeSha256\":\"y\"}",
                StandardCharsets.UTF_8);

        Map<String, Object> res = service.overview();
        assertEquals(Boolean.TRUE, res.get("distExists"));
        @SuppressWarnings("unchecked")
        List<Object> packages = (List<Object>) res.get("packages");
        assertEquals(3, packages.size());
        assertEquals("TSG-UserTool-App-1.2.4.zip", ((com.smartrecruit.admin.dto.ReleasePackageView) res.get("latestApp")).name());
        assertEquals("TSG-UserTool-Runtime-1.2.2.zip", ((com.smartrecruit.admin.dto.ReleasePackageView) res.get("latestRuntime")).name());
        assertTrue(join(res.get("warnings")).contains("minRuntime(1.2.1)"), "实际告警：" + res.get("warnings"));
    }

    @Test
    @DisplayName("概览：目录不存在时给一句人话，而不是抛异常")
    void overviewOnMissingDirIsSoftFailure() {
        ReleaseService missing = new ReleaseService(
                new ReleaseSettings(dist.resolve("not-here").toString(), 20, 400,
                        dist.resolve("not-here/latest.json").toString()),
                new ObjectMapper());
        Map<String, Object> res = missing.overview();
        assertEquals(Boolean.FALSE, res.get("distExists"));
        assertNull(res.get("manifest"));
        assertTrue(join(res.get("warnings")).contains("发布目录不存在"));
    }

    // ── 7. 附加下载（T243） ──────────────────────────────────────────

    @Test
    @DisplayName("附加下载：写入成功且不动 version/files，sha256 归一为小写，备份生成")
    void saveExtrasWritesAndKeepsOtherFields() throws IOException {
        seedWebManifest(WEB_MANIFEST_BASE);

        String body = "[{\"kind\":\" mcp \",\"name\":\" TSG MCP Server 免安装包 \","
                + "\"url\":\"/downloads/tsg-mcp-1.0.0.zip\",\"size\":20155,"
                + "\"sha256\":\"86B48EAC41F82F0D33B17B9D88D0A1B427BC80046AA5784F4102AFBEEA809B23\","
                + "\"note\":\"解压后跑 install-mcp.ps1\"},"
                + "{\"kind\":\"mcp-wheel\",\"name\":\"whl\",\"url\":\"https://example.com/tsg-1.0.0.whl\"}]";

        Map<String, Object> res = service.saveExtras(json(body), 54L);
        assertEquals(2, res.get("count"), "应保存 2 条");
        assertTrue(String.valueOf(res.get("message")).contains("已保存 2 条"), "回给页面的话：" + res.get("message"));
        assertNotNull(res.get("backupName"), "改已有清单必须先备份");

        JsonNode written = readWebManifest();
        // ① 别的字段一个都不能丢（下载页读的就是它们）
        assertEquals("1.3.5", written.path("version").asText(), "version 不能被附加下载改掉");
        assertEquals("1.2.2", written.path("minRuntime").asText());
        assertEquals("setup", written.path("recommended").asText());
        assertEquals("app", written.path("files").get(0).path("kind").asText(), "files 必须原样保留");
        assertTrue(written.path("files").get(0).path("sha256").asText()
                .startsWith("a7e27a8c"), "files[0].sha256 不许被动");

        // ② extras 的规范化：kind/name 去掉首尾空格、sha256 转小写、可选字段缺就不写空值
        JsonNode extras = written.path("extras");
        assertEquals(2, extras.size());
        assertEquals("mcp", extras.get(0).path("kind").asText());
        assertEquals("TSG MCP Server 免安装包", extras.get(0).path("name").asText());
        assertEquals(20155L, extras.get(0).path("size").asLong());
        assertEquals("86b48eac41f82f0d33b17b9d88d0a1b427bc80046aa5784f4102afbeea809b23",
                extras.get(0).path("sha256").asText(), "sha256 统一小写，避免前端大小写比对口径不一致");
        assertEquals("mcp-wheel", extras.get(1).path("kind").asText());
        assertTrue(extras.get(1).path("sha256").isMissingNode(), "没给 sha256 就不要写空字符串");
        assertTrue(extras.get(1).path("size").isMissingNode(), "没给 size 就不要写 0");

        // ③ 临时文件不能留在 dist 里（nginx 直接对外，.part 会被当成真文件下载到）
        assertTrue(partFiles().isEmpty(), ".part 残留：" + partFiles());
    }

    @Test
    @DisplayName("附加下载：坏 URL 拒绝 —— 站内但跳出 /downloads、非 http(s)、相对路径都不行")
    void saveExtrasRejectsBadUrl() throws IOException {
        seedWebManifest(WEB_MANIFEST_BASE);
        String before = Files.readString(dist.resolve("latest.json"), StandardCharsets.UTF_8);

        for (String bad : new String[]{
                "/etc/passwd",                       // 站内但不在 /downloads 下
                "/downloads/../../secret.txt",       // 前缀合法，实际跳出目录
                "ftp://example.com/a.zip",           // 非 http(s)
                "downloads/a.zip",                   // 相对路径
                "javascript:alert(1)"}) {            // 会被渲染成 <a href> 的东西
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> service.saveExtras(json("[{\"kind\":\"mcp\",\"name\":\"n\",\"url\":\"" + bad + "\"}]"), 54L),
                    "这个 url 必须被拒：" + bad);
            assertTrue(e.getMessage().contains("url"), "原因里要点名 url，实际：" + e.getMessage());
        }

        assertEquals(before, Files.readString(dist.resolve("latest.json"), StandardCharsets.UTF_8),
                "被拒之后清单必须一个字节都没动");
    }

    @Test
    @DisplayName("附加下载：坏 sha256 拒绝（长度 / 非十六进制），并报出收到的是什么")
    void saveExtrasRejectsBadSha256() throws IOException {
        seedWebManifest(WEB_MANIFEST_BASE);

        for (String bad : new String[]{"abc123", "86b48eac41f82f0d33b17b9d88d0a1b4", "z".repeat(64)}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> service.saveExtras(json("[{\"kind\":\"mcp\",\"name\":\"n\","
                            + "\"url\":\"/downloads/a.zip\",\"sha256\":\"" + bad + "\"}]"), 54L));
            assertTrue(e.getMessage().contains("sha256"), "实际原因：" + e.getMessage());
            assertTrue(e.getMessage().contains("64 位"), "要说清正确格式，实际：" + e.getMessage());
        }
    }

    @Test
    @DisplayName("附加下载：kind 空 / 重复、name 空 都拒绝（前端的 key 依赖 kind 唯一）")
    void saveExtrasRejectsBadKindAndName() throws IOException {
        seedWebManifest(WEB_MANIFEST_BASE);

        IllegalArgumentException noKind = assertThrows(IllegalArgumentException.class,
                () -> service.saveExtras(json("[{\"kind\":\"  \",\"name\":\"n\",\"url\":\"/downloads/a.zip\"}]"), 54L));
        assertTrue(noKind.getMessage().contains("kind 不能为空"), "实际：" + noKind.getMessage());

        IllegalArgumentException dup = assertThrows(IllegalArgumentException.class,
                () -> service.saveExtras(json("[{\"kind\":\"mcp\",\"name\":\"a\",\"url\":\"/downloads/a.zip\"},"
                        + "{\"kind\":\"mcp\",\"name\":\"b\",\"url\":\"/downloads/b.zip\"}]"), 54L));
        assertTrue(dup.getMessage().contains("kind 重复"), "实际：" + dup.getMessage());

        IllegalArgumentException noName = assertThrows(IllegalArgumentException.class,
                () -> service.saveExtras(json("[{\"kind\":\"mcp\",\"name\":\"\",\"url\":\"/downloads/a.zip\"}]"), 54L));
        assertTrue(noName.getMessage().contains("name 不能为空"), "实际：" + noName.getMessage());
    }

    @Test
    @DisplayName("附加下载：空数组 = 清空（不是把 extras 字段删掉，页面据此收起整块）")
    void saveExtrasClearsWithEmptyArray() throws IOException {
        seedWebManifest(WEB_MANIFEST_BASE.replace("\"extras\": []",
                "\"extras\": [{\"kind\":\"mcp\",\"name\":\"n\",\"url\":\"/downloads/a.zip\"}]"));

        Map<String, Object> res = service.saveExtras(json("[]"), 54L);
        assertEquals(0, res.get("count"));
        assertTrue(String.valueOf(res.get("message")).contains("已清空"), "实际：" + res.get("message"));

        JsonNode written = readWebManifest();
        assertTrue(written.path("extras").isArray(), "extras 仍然存在，只是空数组");
        assertEquals(0, written.path("extras").size());
        assertEquals("1.3.5", written.path("version").asText(), "清空也不能连带删掉别的字段");
    }

    @Test
    @DisplayName("附加下载：清单不存在 → 拒绝且**不创建**文件（否则下载页会变成「清单不可用」）")
    void saveExtrasRefusesWhenWebManifestMissing() {
        ReleaseService noManifest = new ReleaseService(
                new ReleaseSettings(dist.toString(), 20, 400, dist.resolve("nope/latest.json").toString()),
                new ObjectMapper());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> noManifest.saveExtras(json("[{\"kind\":\"mcp\",\"name\":\"n\",\"url\":\"/downloads/a.zip\"}]"), 54L));
        assertTrue(e.getMessage().contains("下载页清单不存在"), "实际：" + e.getMessage());
        assertFalse(Files.exists(dist.resolve("nope/latest.json")),
                "写不出来就别写 —— 半份清单比没有更糟");
    }

    @Test
    @DisplayName("附加下载：空 body / {} 不算清空 —— 拒绝，避免漏传 body 把列表删光")
    void saveExtrasRefusesEmptyBody() throws IOException {
        seedWebManifest(WEB_MANIFEST_BASE.replace("\"extras\": []",
                "\"extras\": [{\"kind\":\"mcp\",\"name\":\"n\",\"url\":\"/downloads/a.zip\"}]"));
        String before = Files.readString(dist.resolve("latest.json"), StandardCharsets.UTF_8);

        IllegalArgumentException nullBody = assertThrows(IllegalArgumentException.class,
                () -> service.saveExtras(null, 54L));
        assertTrue(nullBody.getMessage().contains("请求体不能为空"), "实际：" + nullBody.getMessage());

        IllegalArgumentException emptyObject = assertThrows(IllegalArgumentException.class,
                () -> service.saveExtras(json("{}"), 54L));
        assertTrue(emptyObject.getMessage().contains("必须带 extras 字段"), "实际：" + emptyObject.getMessage());

        assertEquals(before, Files.readString(dist.resolve("latest.json"), StandardCharsets.UTF_8),
                "两种拒绝都不能动文件");
    }

    @Test
    @DisplayName("附加下载：重建 version.json 之后 extras 仍在（两条链路互不覆盖）")
    void rebuildManifestKeepsExtras() throws IOException {
        seedApp("1.2.4");
        seedRuntime("1.2.2");
        seedWebManifest(WEB_MANIFEST_BASE.replace("\"extras\": []",
                "\"extras\": [{\"kind\":\"mcp\",\"name\":\"MCP 免安装包\","
                        + "\"url\":\"/downloads/tsg-mcp-1.0.0.zip\",\"size\":20155}]"));
        String webBefore = Files.readString(dist.resolve("latest.json"), StandardCharsets.UTF_8);

        service.rebuildManifest("T243 验收：重建一次", 54L);

        String webAfter = Files.readString(dist.resolve("latest.json"), StandardCharsets.UTF_8);
        assertEquals(webBefore, webAfter, "重建清单只该写 version.json，latest.json 一个字节都不该变");
        JsonNode web = readWebManifest();
        assertEquals(1, web.path("extras").size());
        assertEquals("mcp", web.path("extras").get(0).path("kind").asText());
        // 顺带证明 version.json 也真的写出来了（不是"什么都没发生"）
        assertTrue(Files.readString(dist.resolve("version.json"), StandardCharsets.UTF_8).contains("\"version\": \"1.2.4\""));
    }

    @Test
    @DisplayName("附加下载：extras 被写成非数组 / 混进非对象条目 → 概览给告警但不崩")
    void overviewToleratesBrokenExtras() throws IOException {
        seedWebManifest("{\"version\":\"1.3.5\",\"extras\":\"oops\"}");
        Map<String, Object> res = service.overview();
        assertEquals(0, ((List<?>) res.get("extras")).size());
        assertTrue(join(res.get("warnings")).contains("extras 不是数组"), "实际告警：" + res.get("warnings"));

        seedWebManifest("{\"version\":\"1.3.5\",\"extras\":[{\"kind\":\"mcp\",\"name\":\"n\",\"url\":\"/downloads/a.zip\"},7]}");
        Map<String, Object> res2 = service.overview();
        assertEquals(1, ((List<?>) res2.get("extras")).size(), "对象条目照常返回");
        assertTrue(join(res2.get("warnings")).contains("第 2 条不是对象"), "实际告警：" + res2.get("warnings"));
    }

    // ── 8. 纯函数 ───────────────────────────────────────────────────

    @Test
    @DisplayName("版本比较按数字比：1.2.10 > 1.2.9（不是字符串序）")
    void versionCompareIsNumeric() {
        assertTrue(ReleaseService.compareVersions("1.2.10", "1.2.9") > 0);
        assertTrue(ReleaseService.compareVersions("1.2.9", "1.2.10") < 0);
        assertEquals(0, ReleaseService.compareVersions("1.2.4", "1.2.4"));
        assertTrue(ReleaseService.compareVersions("2.0.0", "1.99.99") > 0);
    }

    @Test
    @DisplayName("大小格式化与指纹截断")
    void formattingHelpers() {
        assertEquals("512 B", ReleaseService.humanSize(512));
        assertEquals("1.0 KB", ReleaseService.humanSize(1024));
        assertEquals("310.5 KB", ReleaseService.humanSize(317991));
        assertEquals("12.3 MB", ReleaseService.humanSize(12_900_000));
        assertEquals("b553e710dcab", ReleaseService.prefix12("b553e710dcab7cfb6c15ebc8ea319f83"));
        assertEquals("-", ReleaseService.prefix12(null));
    }

    // ==================================================================
    // 测试用的小工具
    // ==================================================================

    /** 造的 App 包：包内 version 与文件名一致，minRuntime 固定 1.2.2。 */
    private void seedApp(String version) throws IOException {
        byte[] bytes = zipOf(Map.of("app/app-info.json", appInfo(version, "1.2.2")));
        Files.write(dist.resolve("TSG-UserTool-App-" + version + ".zip"), bytes);
        writeSidecar("TSG-UserTool-App-" + version + ".zip");
        // 时间戳拉开，保证"最新包"是可预期的（Windows 文件系统精度足够）
        sleepToDistinguish();
    }

    private void seedRuntime(String version) throws IOException {
        byte[] bytes = zipOf(Map.of("runtime.json",
                "{\"runtime_version\":\"" + version + "\",\"schema\":1}"));
        Files.write(dist.resolve("TSG-UserTool-Runtime-" + version + ".zip"), bytes);
        writeSidecar("TSG-UserTool-Runtime-" + version + ".zip");
        sleepToDistinguish();
    }

    private void writeSidecar(String packageName) throws IOException {
        String hash = sha256(dist.resolve(packageName));
        Files.writeString(dist.resolve(packageName + ".sha256"), hash + " *" + packageName,
                StandardCharsets.UTF_8);
    }

    private static void sleepToDistinguish() {
        try {
            Thread.sleep(20L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String appInfo(String version, String minRuntime) {
        return "{\"schema\":1,\"product\":\"TSG-UserTool\",\"layer\":\"app\",\"version\":\""
                + version + "\",\"minRuntime\":\"" + minRuntime + "\"}";
    }

    private static byte[] zipOf(Map<String, String> entries) throws IOException {
        Map<String, byte[]> raw = new LinkedHashMap<>();
        entries.forEach((k, v) -> raw.put(k, v.getBytes(StandardCharsets.UTF_8)));
        return zipOfBinary(raw);
    }

    private static byte[] zipOfBinary(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(entry.getKey()));
                zos.write(entry.getValue());
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte b : digest.digest(Files.readAllBytes(file))) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertArrayEqualsBytes(byte[] expected, byte[] actual) {
        assertArrayEqualsBytes(expected, actual, null);
    }

    private static void assertArrayEqualsBytes(byte[] expected, byte[] actual, String hint) {
        assertEquals(expected.length, actual.length, hint == null ? "字节长度不一致" : hint + "（字节长度不一致）");
        for (int i = 0; i < expected.length; i++) {
            if (expected[i] != actual[i]) {
                throw new AssertionError("第 " + i + " 个字节不一致（备份内容被改动了）");
            }
        }
    }

    // ── T243：附加下载用的夹具 ───────────────────────────────────────

    /** 把下载页清单写进临时目录（不碰 E:\ds\downloads 那份真文件）。 */
    private void seedWebManifest(String json) throws IOException {
        Files.writeString(dist.resolve("latest.json"), json, StandardCharsets.UTF_8);
    }

    private JsonNode readWebManifest() throws IOException {
        return mapper.readTree(Files.readString(dist.resolve("latest.json"), StandardCharsets.UTF_8));
    }

    private JsonNode json(String raw) {
        try {
            return mapper.readTree(raw);
        } catch (IOException e) {
            throw new IllegalStateException("测试里的 JSON 写错了：" + raw, e);
        }
    }

    /** dist 里残存的 {@code .upload-*.zip.part} —— 失败清理的验收点。 */
    private List<String> partFiles() throws IOException {
        return listing().stream()
                .map(p -> p.getFileName().toString())
                .filter(n -> n.startsWith(".upload-") || n.endsWith(".part"))
                .collect(Collectors.toList());
    }

    private List<String> packageFiles() throws IOException {
        return listing().stream()
                .map(p -> p.getFileName().toString())
                .filter(n -> n.endsWith(".zip"))
                .collect(Collectors.toList());
    }

    private List<Path> listing() throws IOException {
        try (Stream<Path> stream = Files.list(dist)) {
            return stream.collect(Collectors.toList());
        }
    }

    private static String join(Object value) {
        if (value == null) {
            return "";
        }
        return String.valueOf(value);
    }
}

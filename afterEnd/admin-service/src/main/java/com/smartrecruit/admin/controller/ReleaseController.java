package com.smartrecruit.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartrecruit.admin.service.ReleaseService;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 发布管理（T128）：让"更新安装包"这件事不需要命令行。
 *
 * <p>四个端点：
 * <ul>
 *   <li>{@code GET  /api/admin/release} —— 当前 version.json + dist 里的包列表；</li>
 *   <li>{@code POST /api/admin/release/upload} —— multipart（{@code kind=app|runtime} + {@code file}）；</li>
 *   <li>{@code POST /api/admin/release/manifest} —— 依据现有包重写 version.json（等价于脚本 -Apply）；</li>
 *   <li>{@code POST /api/admin/release/extras} —— T243：全量覆盖下载页 latest.json 里的 extras。</li>
 * </ul>
 *
 * <p><b>安全</b>：整组端点挂在 {@code /api/admin/**} 下，由 {@code SecurityConfig} 注册的
 * {@code AdminOnlyAuthFilter} 统一拦截（无 token → HTTP 401；role≠1 → HTTP 403），
 * 所以本类不再写第二层判定。这里只<b>读</b>一次 Authorization 拿 userId 写审计日志 ——
 * 是"谁传的包"的唯一来源，Filter 校验通过后 token 一定可解。
 *
 * <p><b>为什么校验失败返回真的 HTTP 400，而不是本项目惯用的「HTTP 200 + body.code」</b>：
 * 这是<b>操作失败</b>而不是<b>业务状态</b>，工单也明确要求"后端 400 且给明确原因"。
 * 两种口径都照顾到了：HTTP 状态是 400，body 里的 {@code code} 同样是 400，
 * 前端读 {@code error.response.data.message} 或 {@code body.message} 都能拿到那句话。
 * （/api/admin 下的鉴权失败本来就是真 HTTP 401/403 —— 这里与它同一个风格，不算新口径。）
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/release")
@RequiredArgsConstructor
public class ReleaseController {

    private final ReleaseService releaseService;

    /** 当前清单 + dist 里的包列表（只读）。 */
    @GetMapping
    public Result<Map<String, Object>> overview() {
        return Result.success(releaseService.overview());
    }

    /**
     * 上传一个发布包。
     *
     * @param kind           {@code app} 或 {@code runtime}
     * @param file           包本体（表单字段名必须是 file）
     * @param allowDowngrade 允许版本降级（回滚），默认 false
     */
    @PostMapping("/upload")
    public ResponseEntity<Result<Map<String, Object>>> upload(
            @RequestParam("kind") String kind,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "allowDowngrade", defaultValue = "false") boolean allowDowngrade,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long operator = TokenAuth.userId(authorization);
        try {
            return ResponseEntity.ok(Result.success(
                    releaseService.upload(file, kind, allowDowngrade, operator)));
        } catch (IllegalArgumentException e) {
            // 校验类失败：原因原样回给页面（"不是有效的 zip 包"/"版本降级被拒绝"…）
            log.warn("发布包上传失败：operator={} kind={} file={}，原因={}",
                    operator, kind, file == null ? null : file.getOriginalFilename(), e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Result.error(HttpStatus.BAD_REQUEST.value(), e.getMessage()));
        }
    }

    /**
     * 重建 version.json。
     *
     * <p>body 可空：{@code {"notes": "本次改了什么"}}。notes 为空时不写空串，
     * 只追加一条"发布 x.y.z：App … / Runtime …"的机器生成说明（与脚本一致）。
     */
    @PostMapping("/manifest")
    public ResponseEntity<Result<Map<String, Object>>> rebuildManifest(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long operator = TokenAuth.userId(authorization);
        Object notes = body == null ? null : body.get("notes");
        try {
            return ResponseEntity.ok(Result.success(
                    releaseService.rebuildManifest(notes == null ? null : String.valueOf(notes), operator)));
        } catch (IllegalArgumentException e) {
            log.warn("重建发布清单失败：operator={}，原因={}", operator, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Result.error(HttpStatus.BAD_REQUEST.value(), e.getMessage()));
        }
    }

    /**
     * T243：全量覆盖「附加下载」（下载页 {@code /downloads/latest.json} 里的 {@code extras}）。
     *
     * <p>body 两种形态都收：裸数组 {@code [{kind,name,url,...}]}，或 {@code {"extras":[...]}}。
     * 前端发后者（留出以后加开关的位置），裸数组是为了 {@code curl} 手调时少写一层括号 ——
     * 两种都由 Service 归一。
     *
     * <p>空数组 {@code []}（或 {@code {"extras":[]}}）= 清空：下载页会把整块「附加下载」收起来
     * （不是渲染空卡片）。但<b>空 body / {@code {}} 不算清空</b> —— 那是 400：
     * 清空是破坏性动作，必须由调用方明确写出来，不能让漏传 body 的客户端悄悄删光。
     *
     * <p>校验失败仍然返回**真 HTTP 400** + 那句具体原因（第几条、哪个字段、收到的是什么），
     * 口径与 upload/manifest 一致。
     */
    @PostMapping("/extras")
    public ResponseEntity<Result<Map<String, Object>>> saveExtras(
            @RequestBody(required = false) JsonNode body,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long operator = TokenAuth.userId(authorization);
        try {
            return ResponseEntity.ok(Result.success(releaseService.saveExtras(body, operator)));
        } catch (IllegalArgumentException e) {
            log.warn("保存附加下载失败：operator={}，原因={}", operator, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Result.error(HttpStatus.BAD_REQUEST.value(), e.getMessage()));
        }
    }
}

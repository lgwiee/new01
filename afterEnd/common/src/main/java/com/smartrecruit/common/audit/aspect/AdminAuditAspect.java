package com.smartrecruit.common.audit.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.audit.entity.AdminAuditLog;
import com.smartrecruit.common.audit.mapper.AdminAuditMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * D 级危险操作的统一审计切面（T217）。
 *
 * <p><b>硬要求：审计失败只 WARN，绝不回滚业务。</b>
 * 所有构建记录与写库的代码都放在 finally 的 try/catch(Throwable) 里；
 * 业务异常先记下来再原样抛出，业务返回值一律原样返回。
 * 原因见 {@code docs/04-权限与审计.md} §5 —— 日志库抖一下不能挡住正常核实。
 *
 * <p>成功/失败都在方法返回后判定：抛异常、返回非 200 业务码、
 * 返回非 2xx 的 {@code ResponseEntity} 都记 {@code FAIL} 并带 {@code error_msg}。
 *
 * <p><b>T223 ③ 追加一条</b>：方法正常返回、{@code code=200}，但返回体
 * {@code data.status == "FAILED"} 也记 {@code FAIL}。典型案例是 {@code APPLY_SEND}——
 * 采集端发送失败时业务照样返回 {@code Result.success(view)}，只是 view 的状态是 FAILED；
 * 按"只看 code"的旧口径，这条会记成 SUCCESS，审计就成了"帮失败背书"。
 */
@Slf4j
@Aspect
@Component
@ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
@RequiredArgsConstructor
public class AdminAuditAspect {

    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");
    private static final String TRUNCATE_SUFFIX = "...(truncated)";
    /** T223：返回体里唯一会被判成"业务失败"的状态值（见 {@link #failedBusinessStatus}）。 */
    private static final String FAILED_STATUS = "FAILED";

    private final AdminAuditMapper mapper;
    private final ObjectMapper objectMapper;
    private final DefaultParameterNameDiscoverer nameDiscoverer = new DefaultParameterNameDiscoverer();

    @Around("@annotation(auditAction)")
    public Object around(ProceedingJoinPoint joinPoint, AuditAction auditAction) throws Throwable {
        Object returned = null;
        Throwable failure = null;
        try {
            returned = joinPoint.proceed();
            return returned;
        } catch (Throwable t) {
            failure = t;
            throw t;
        } finally {
            try {
                mapper.insert(buildRecord(joinPoint, auditAction, returned, failure));
            } catch (Throwable auditError) {
                // 硬要求：这里只允许 WARN。日志库异常绝不能冒泡到业务线程。
                log.warn("[T217] 审计写入失败（按设计不影响业务）：action={}",
                        auditAction.action(), auditError);
            }
        }
    }

    private AdminAuditLog buildRecord(ProceedingJoinPoint joinPoint, AuditAction auditAction,
                                      Object returned, Throwable failure) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Object[] args = joinPoint.getArgs();
        String[] names = parameterNames(method, signature);

        AdminAuditLog record = new AdminAuditLog();
        record.setAction(trim(auditAction.action(), 64));
        record.setLevel(trim(auditAction.level(), 8));
        record.setTargetType(trim(auditAction.target(), 32));
        record.setTargetId(trim(resolveTargetId(method, args, names, auditAction), 64));
        record.setParams(serializeParams(method, args, names));

        HttpServletRequest request = currentRequest();
        fillOperator(record, request);
        record.setIp(trim(resolveIp(request), 64));

        String[] status = statusOf(returned, failure);
        record.setResult(status[0]);
        record.setErrorMsg(trim(status[1], 255));
        return record;
    }

    // ==================== 操作者 / IP ====================

    private HttpServletRequest currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        return attributes instanceof ServletRequestAttributes servlet
                ? servlet.getRequest() : null;
    }

    private void fillOperator(AdminAuditLog record, HttpServletRequest request) {
        Long userId = null;
        String username = null;
        if (request != null) {
            String token = TokenAuth.resolveToken(request.getHeader(JwtUtils.HEADER_NAME));
            if (token != null) {
                userId = JwtUtils.getUserId(token);
                username = JwtUtils.getUsername(token);
            }
        }
        if (userId == null) {
            // operator_id / operator_name 是 NOT NULL。解析不出身份时不能写 null 把审计本身搞挂，
            // 用 0/unknown 占位并 WARN；受保护的端点前面有 AdminOnlyAuthFilter，正常路径不会走这里。
            log.warn("[T217] 审计无法从 token 解析操作者，action={}，记为 0/unknown", record.getAction());
            userId = 0L;
        }
        record.setOperatorId(userId);
        record.setOperatorName(trim(username == null ? "unknown" : username, 64));
    }

    private String resolveIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String first = forwarded.split(",", 2)[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        return request.getRemoteAddr();
    }

    // ==================== target_id ====================

    private String resolveTargetId(Method method, Object[] args, String[] names, AuditAction auditAction) {
        Parameter[] parameters = method.getParameters();
        Annotation[][] annotations = method.getParameterAnnotations();

        // ① 注解显式指定参数名（同时匹配 Java 参数名与 @PathVariable 的 value/name）
        if (!auditAction.targetIdParam().isBlank()) {
            for (int i = 0; i < parameters.length; i++) {
                if (auditAction.targetIdParam().equals(names[i])
                        || auditAction.targetIdParam().equals(pathVariableName(annotations[i]))) {
                    return asText(args[i]);
                }
            }
        }
        // ② 第一个 @PathVariable（本单端点都是 id / jobId / taskId 这类目标对象）
        for (int i = 0; i < annotations.length; i++) {
            if (pathVariableName(annotations[i]) != null) {
                return asText(args[i]);
            }
        }
        // ③ 第一个 Long/Integer 参数（工单允许的兜底口径）
        for (Object arg : args) {
            if (arg instanceof Long || arg instanceof Integer) {
                return asText(arg);
            }
        }
        return null;
    }

    private String pathVariableName(Annotation[] annotations) {
        for (Annotation annotation : annotations) {
            if (annotation instanceof PathVariable pathVariable) {
                if (!pathVariable.value().isEmpty()) {
                    return pathVariable.value();
                }
                if (!pathVariable.name().isEmpty()) {
                    return pathVariable.name();
                }
                // @PathVariable 没写名字（依赖编译参数名），也算命中
                return "";
            }
        }
        return null;
    }

    private String asText(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    // ==================== params 脱敏 ====================

    private String serializeParams(Method method, Object[] args, String[] names) {
        Map<String, Object> payload = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            // Authorization 头本身就是 token，整项不进 params
            if (isAuthorizationParam(method.getParameterAnnotations()[i], names[i])) {
                continue;
            }
            payload.put(names[i], sanitize(convert(args[i]), 0));
        }
        try {
            return trim(objectMapper.writeValueAsString(payload), 1000);
        } catch (Exception e) {
            log.warn("[T217] 审计参数序列化失败，params 记为空（不影响业务）", e);
            return null;
        }
    }

    private boolean isAuthorizationParam(Annotation[] annotations, String name) {
        if (name != null && name.equalsIgnoreCase("authorization")) {
            return true;
        }
        for (Annotation annotation : annotations) {
            if (annotation instanceof RequestHeader header) {
                String headerName = header.value().isEmpty() ? header.name() : header.value();
                if (headerName.equalsIgnoreCase(JwtUtils.HEADER_NAME)) {
                    return true;
                }
            }
        }
        return false;
    }

    private Object convert(Object arg) {
        if (arg == null) {
            return null;
        }
        if (arg instanceof HttpServletRequest || arg instanceof jakarta.servlet.http.HttpServletResponse) {
            return "<servlet-object>";
        }
        try {
            return objectMapper.convertValue(arg, Object.class);
        } catch (Exception e) {
            // DTO 里有不可序列化的字段时，宁可留个类型标记，也不能让审计把业务挡住
            return "<unserializable:" + arg.getClass().getSimpleName() + ">";
        }
    }

    private Object sanitize(Object value, int depth) {
        if (value == null || depth > 6) {
            return value;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> clean = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                String lower = key.toLowerCase();
                if (lower.contains("password") || lower.contains("passwd")
                        || lower.contains("token") || lower.contains("authorization")
                        || lower.contains("secret") || lower.contains("email")) {
                    continue;
                }
                Object item = entry.getValue();
                if (lower.contains("phone") || lower.contains("mobile") || lower.contains("tel")) {
                    clean.put(key, maskMobile(asText(item)));
                } else {
                    clean.put(key, sanitize(item, depth + 1));
                }
            }
            return clean;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> clean = new ArrayList<>();
            for (Object item : collection) {
                clean.add(sanitize(item, depth + 1));
            }
            return clean;
        }
        if (value instanceof Object[] array) {
            List<Object> clean = new ArrayList<>();
            for (Object item : array) {
                clean.add(sanitize(item, depth + 1));
            }
            return clean;
        }
        if (value instanceof String text) {
            return maskMobile(text);
        }
        return value;
    }

    private String maskMobile(String text) {
        return text == null ? null : MOBILE.matcher(text).replaceAll("$1****$3");
    }

    // ==================== 成功 / 失败判定 ====================

    private String[] statusOf(Object returned, Throwable failure) {
        if (failure != null) {
            String message = failure.getMessage() == null ? "" : failure.getMessage();
            return new String[]{"FAIL", failure.getClass().getSimpleName() + ": " + message};
        }
        if (returned instanceof ResponseEntity<?> response) {
            int httpStatus = response.getStatusCode().value();
            if (httpStatus < 200 || httpStatus >= 300) {
                return new String[]{"FAIL", "HTTP " + httpStatus};
            }
            return statusOfBody(response.getBody());
        }
        return statusOfBody(returned);
    }

    private String[] statusOfBody(Object body) {
        if (body instanceof Result<?> result) {
            Integer code = result.getCode();
            if (code == null || code != 200) {
                return new String[]{"FAIL", "业务码 " + code + "：" + result.getMessage()};
            }
            // T223 ③：正常返回也可能"业务失败" —— 投递在采集端失败时返回的是
            // Result.success(view) 而 view.status=FAILED。只看 code 会把"没发出去"记成"发出去了"。
            String failedStatus = failedBusinessStatus(result.getData());
            if (failedStatus != null) {
                return new String[]{"FAIL",
                        "业务状态 " + failedStatus + "：" + failureMessage(result.getMessage())};
            }
        }
        return new String[]{"SUCCESS", null};
    }

    /**
     * 返回体里的业务状态是不是 {@code FAILED}（T223）。
     *
     * <p>只认这一个字面量，不做"非 SUCCESS 即失败"的推断：
     * {@code SENT / APPROVED / VIEWED / DISABLED / 0 / 1} 这些词本身是<b>正常</b>业务状态，
     * 按"不等于 SUCCESS 就算失败"判会把大量成功操作记成 FAIL，那种审计比不记更误导。
     *
     * <p>两种形态都认：{@code Map}（data.status 键）与 POJO（{@code getStatus()} 返回 String）。
     * 拿不到状态（data 为 null / 是 List / 没有 getStatus）一律当"不是失败"，不抛异常 ——
     * 审计判定出错绝不能连累业务。
     */
    private String failedBusinessStatus(Object data) {
        if (data == null) {
            return null;
        }
        if (data instanceof Map<?, ?> map) {
            Object status = map.get("status");
            return isFailedStatus(status) ? String.valueOf(status).trim() : null;
        }
        try {
            Method getter = data.getClass().getMethod("getStatus");
            if (getter.getReturnType() != String.class) {
                return null;
            }
            Object status = getter.invoke(data);
            return isFailedStatus(status) ? String.valueOf(status).trim() : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private boolean isFailedStatus(Object status) {
        return status instanceof String text && FAILED_STATUS.equalsIgnoreCase(text.trim());
    }

    /**
     * 失败原因：优先用返回体的 message；没有（或只是一句成功文案）就给一句如实的兜底。
     *
     * <p>为什么要排掉 "操作成功"：{@code Result.success(data)} 会把 code=200 的默认文案塞进
     * message，业务失败时它仍然是"操作成功"。直接拼上去会写出
     * "业务状态 FAILED：操作成功"这种自相矛盾的审计。
     */
    private String failureMessage(String message) {
        if (message == null) {
            return "业务失败但未抛异常";
        }
        String text = message.trim();
        if (text.isEmpty() || "success".equalsIgnoreCase(text) || "ok".equalsIgnoreCase(text)
                || "操作成功".equals(text)) {
            return "业务失败但未抛异常";
        }
        return text;
    }

    // ==================== 工具 ====================

    private String[] parameterNames(Method method, MethodSignature signature) {
        String[] names = nameDiscoverer.getParameterNames(method);
        if (names == null) {
            names = signature.getParameterNames();
        }
        if (names == null) {
            names = new String[method.getParameterCount()];
        }
        for (int i = 0; i < names.length; i++) {
            if (names[i] == null) {
                names[i] = "arg" + i;
            }
        }
        return names;
    }

    private String trim(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max - TRUNCATE_SUFFIX.length()) + TRUNCATE_SUFFIX;
    }
}

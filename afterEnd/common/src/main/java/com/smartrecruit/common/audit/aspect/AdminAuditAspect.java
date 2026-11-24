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
 */
@Slf4j
@Aspect
@Component
@ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
@RequiredArgsConstructor
public class AdminAuditAspect {

    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");
    private static final String TRUNCATE_SUFFIX = "...(truncated)";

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
        }
        return new String[]{"SUCCESS", null};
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

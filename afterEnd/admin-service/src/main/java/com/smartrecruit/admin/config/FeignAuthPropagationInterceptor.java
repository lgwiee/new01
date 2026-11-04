package com.smartrecruit.admin.config;

import com.smartrecruit.common.result.ResultStatusAdvice;
import com.smartrecruit.common.utils.JwtUtils;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 把当前请求的 {@code Authorization} 头透传给下游 Feign 调用（T51/E3 的配套改动）。
 *
 * <p><b>为什么必须有它</b>：resume-service 的 {@code GET /api/resume/admin/list}
 * （全部简历，含手机号）加了"必须 role=1"之后，admin-service 再不带身份去调就会 403，
 * 管理端简历列表会直接空掉。本拦截器把<b>管理员自己的 token</b>带下去，页面照常。
 *
 * <p><b>为什么这不算放宽权限</b>：透传的是调用者自己的 token，
 * 下游仍然按 role=1 判定；管理员拿到的仍是它本来就该看到的数据。
 *
 * <p><b>没有请求上下文时不传</b>：定时任务里拿不到当前请求，保持原行为（不带头），
 * 由下游按匿名处理 —— 宁可让内部调用失败，也不伪造身份。
 *
 * <p><b>T170：顺带打一个 {@code X-SR-Feign-Call: 1} 标记</b>。
 * 下游 common 的 {@code ResultStatusAdvice} 见到它就不把 body.code 翻成 HTTP 状态码，
 * 保持"200 + code"这一套跨服务契约。不加这个标记会打断两条已有逻辑：
 * {@code GET /api/job/admin/jobs/backfill-jd/{taskId}} 的"任务已过期"（body.code=404）
 * 与 {@code backfill-jd} / {@code crawl-budget} 的"额度不足"（body.code=429）——
 * 它们一旦变成真 404/429，Feign 的 {@code ErrorDecoder} 会先抛异常，body 里的数字就丢了。
 * 这个头<b>必须最先打</b>：下面几条 return 是"不传身份"的分支，
 * 而"这是一次服务间调用"与有没有身份无关。
 * 标记常量取 {@code ResultStatusAdvice.FEIGN_CALL_HEADER}，保证打/认只有一个出处。
 */
@Slf4j
@Component
public class FeignAuthPropagationInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        template.header(ResultStatusAdvice.FEIGN_CALL_HEADER, "1");
        if (template.headers().containsKey(JwtUtils.HEADER_NAME)) {
            return;
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return;
        }
        String header = attrs.getRequest().getHeader(JwtUtils.HEADER_NAME);
        if (header == null || header.isBlank()) {
            return;
        }
        template.header(JwtUtils.HEADER_NAME, header);
    }
}

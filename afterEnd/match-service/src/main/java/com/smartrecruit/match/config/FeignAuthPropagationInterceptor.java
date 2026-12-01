package com.smartrecruit.match.config;

import com.smartrecruit.common.job.SearchJobIngestBatch;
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
 * <p><b>为什么必须有它</b>：resume-service 的 {@code GET /api/resume/{id}} 加了归属校验之后，
 * 不带 token 一律 401。而 match-service 原来调它时<b>从来不带 token</b>，
 * 于是推荐（{@code /api/match/recommend}）、推荐详情、单次匹配、AI 解读四条链路
 * 会一起拿到"简历不存在"。本拦截器把调用方的身份带下去，
 * 这几条链路才能在"加了鉴权"之后照常工作。
 *
 * <p><b>为什么这不算放宽权限</b>：透传的是<b>调用者自己的 token</b>，
 * 下游仍然按"本人或管理员"判定。也就是说 match-service 现在只能读到
 * <b>发起请求的那个用户</b>的简历，比原来"谁都能读"更严，而不是更松。
 *
 * <p><b>不覆盖已有的头</b>：{@code UserAiFeignClient} 自己用 {@code @RequestHeader} 传
 * Authorization（决定"用谁的 Key、扣谁的额度"），那条路径保持原样。
 *
 * <p><b>没有请求上下文时不传</b>：定时任务 / {@code @Async} 线程里
 * {@code RequestContextHolder} 拿不到 attributes，此时保持原行为（不带头），
 * 由下游按匿名处理 —— 宁可让内部调用失败，也不要伪造一个身份出去。
 *
 * <p><b>T170：顺带打一个 {@code X-SR-Feign-Call: 1} 标记</b>。
 * 下游 common 的 {@code ResultStatusAdvice} 见到它就不把 body.code 翻成 HTTP 状态码，
 * 保持"200 + code"这一套跨服务契约 —— 理由与 {@code /internal/**} 相同：
 * Feign 的 {@code ErrorDecoder} 见到非 2xx 会先抛异常，body 里那组数字就丢了。
 * 这个头<b>必须最先打</b>：下面三条 return 是"不传身份"的分支，
 * 但"这是一次服务间调用"这个事实与有没有身份无关。
 * 标记常量取 {@code ResultStatusAdvice.FEIGN_CALL_HEADER}，保证打/认只有一个出处。
 */
@Slf4j
@Component
public class FeignAuthPropagationInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        template.header(ResultStatusAdvice.FEIGN_CALL_HEADER, "1");
        if (SearchJobIngestBatch.PATH.equals(template.path()) || template.headers().containsKey(JwtUtils.HEADER_NAME)) {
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

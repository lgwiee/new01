package com.smartrecruit.match.config;

import com.smartrecruit.common.result.ResultStatusAdvice;
import feign.RequestTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collection;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T170：服务间 Feign 调用必须带上 {@code X-SR-Feign-Call} 标记，
 * 否则下游会把 body.code 翻成真 HTTP 状态码，Feign 的 ErrorDecoder 先抛异常、body 里的数字丢失。
 *
 * <p>本用例不需要 mock 请求上下文：标记是在"要不要透传身份"那几条 return <b>之前</b>打的，
 * 正是这个顺序保证"没有身份的调用也仍然是一次内部调用"。
 */
class FeignCallHeaderT170Test {

    @Test
    @DisplayName("T170-9 无请求上下文时也会打上内部调用标记")
    void alwaysMarksFeignCall() {
        RequestTemplate template = new RequestTemplate();

        new FeignAuthPropagationInterceptor().apply(template);

        Collection<String> values = template.headers().get(ResultStatusAdvice.FEIGN_CALL_HEADER);
        assertThat(values).containsExactly("1");
    }
}

package com.smartrecruit.match.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T211：招呼语草稿的硬拦截。
 *
 * <p>工单要求"手机号 / 邮箱 / 薪资各一条"，这里按类别各给一条真实语料，
 * 再补一条"合规草稿必须放行"——只测拦截不测放行，等于没测（守卫把一切都拦掉也能全绿）。
 */
class GreetingGuardTest {

    @Test
    @DisplayName("手机号：丢弃")
    void blocksPhone() {
        String text = "你好，我做过 Java 后台开发，方便的话可以直接联系我 13812345678，希望能进一步沟通。";
        assertThat(GreetingGuard.detect(text)).isEqualTo("phone");
        assertThat(GreetingGuard.blocked(text)).isTrue();
    }

    @Test
    @DisplayName("邮箱：丢弃")
    void blocksEmail() {
        String text = "你好，我有两年 Java 开发经验，简历和作品可以发到 zhang.wei@example.com，希望能进一步沟通。";
        assertThat(GreetingGuard.detect(text)).isEqualTo("email");
        assertThat(GreetingGuard.blocked(text)).isTrue();
    }

    @Test
    @DisplayName("薪资：丢弃（关键词与 20-30K 这种写法都算）")
    void blocksSalary() {
        String keyword = "你好，我做过 Spring 项目，期望薪资可以谈，希望能进一步沟通。";
        assertThat(GreetingGuard.detect(keyword)).isEqualTo("salary");

        String range = "你好，我做过 Spring 项目，期望 20-30K，希望能进一步沟通。";
        assertThat(GreetingGuard.detect(range)).isEqualTo("salary");
    }

    @Test
    @DisplayName("微信 / QQ / 承诺性表述：丢弃")
    void blocksWechatQqAndPromise() {
        assertThat(GreetingGuard.detect("你好，我做过 Java 开发，微信同号，方便细聊。")).isEqualTo("wechat");
        assertThat(GreetingGuard.detect("你好，我做过 Java 开发，QQ 联系更方便。")).isEqualTo("qq");
        assertThat(GreetingGuard.detect("你好，我可以内推你进组，希望能进一步沟通。")).isEqualTo("promise");
    }

    @Test
    @DisplayName("合规草稿：放行（含年份、技能名、技术栈数字都不该误杀）")
    void allowsCleanDraft() {
        String text = "你好，我做过 Java、MySQL 相关开发，看到岗位要求里有 Redis，"
                + "我的项目里用过缓存，和我的经历比较契合，希望能进一步沟通，了解一下岗位的具体情况。";
        assertThat(GreetingGuard.detect(text)).isNull();
        assertThat(GreetingGuard.blocked(text)).isFalse();

        // "Spring Boot 3" 这类版本号不是薪资，必须放行
        assertThat(GreetingGuard.blocked("你好，我用过 Spring Boot 3 做过接口开发，希望能进一步沟通。")).isFalse();
    }
}

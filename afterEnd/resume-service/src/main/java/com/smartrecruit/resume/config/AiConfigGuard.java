package com.smartrecruit.resume.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动守卫：AI key 没配时把话说清楚，但**不许**因此拉垮启动（T81/§D-3）。
 *
 * <p><b>为什么需要它</b>：T81/§D-1 把 {@code ai.api.api-key} 的默认值改成了空。
 * 改完之后，如果部署时忘了注入 {@code DEEPSEEK_API_KEY}，服务会静默地"带病运行"——
 * 页面一切正常，只有某天用户上传简历才发现解析永远失败，而那时翻日志只会看到
 * 一句埋在业务日志里的 {@code IllegalStateException}。
 * 本类的作用是把这件事**提前到启动那一刻**并在日志里顶到 WARN 级别：
 * 不是加一道校验，而是让"忘了配"这件事**可观测**。
 *
 * <p><b>为什么是 WARN 而不是启动失败</b>（与 JWT 的处理刻意相反，别搞混）：
 * <ul>
 *   <li>{@code app.jwt.secret} 没配 ⇒ **启动失败**。因为没密钥则全站鉴权形同虚设，
 *       带病运行等于把系统敞开给人进；</li>
 *   <li>{@code ai.api.api-key} 没配 ⇒ **只 WARN 照常起**。因为它只影响"简历解析"
 *       这一个增强功能，岗位浏览 / 匹配 / 投递这些主链路不依赖它。
 *       为一个可降级的能力拉垮整个 resume-service，是把可用性当成了安全性的代价 ——
 *       而这个代价并不换来任何安全收益（没 key 时解析入口本来就是 fail-closed 的，
 *       见 {@code ResumeParseServiceImpl#parseAsync} 里那句"未配置…无法调用 DeepSeek 解析"）。</li>
 * </ul>
 *
 * <p><b>为什么用 {@code ApplicationRunner} 而不是 {@code @PostConstruct}</b>：
 * {@code @PostConstruct} 在本 bean 构造完就跑，那时 {@code @Value} 虽然已注入，
 * 但日志系统 / 其它 bean 未必就绪，WARN 可能淹没在一堆初始化输出里；
 * {@code ApplicationRunner} 在<b>上下文就绪后、开始接收流量前</b>执行，
 * 这条 WARN 会稳稳落在"启动完成的最后几行"，运维一眼能看到。
 *
 * <p>⚠️ <b>日志里绝不能出现 key 本身</b>：只打长度。服务日志经常被整段贴到
 * 工单 / 群聊 / 答辩演示里，打出来等于泄露。这是本类最重要的纪律。
 */
@Slf4j
@Component
public class AiConfigGuard implements ApplicationRunner {

    /**
     * 与 {@code ResumeParseServiceImpl#apiKey} 读的是同一个配置项，默认值同样是空。
     * 这里<b>不</b>复用它：跨 Bean 传一个配置值会把"守卫"和"业务"耦在一起，
     * 而守卫应当在业务 Bean 出问题时也照样能跑。
     */
    @Value("${ai.api.api-key:}")
    private String apiKey;

    @Override
    public void run(ApplicationArguments args) {
        if (apiKey == null || apiKey.isBlank()) {
            log.warn("================================================================");
            log.warn("未配置 ai.api.api-key：简历解析将不可用，AI 建议将走规则降级。");
            log.warn("  · 影响范围：仅「上传简历后自动解析」与「手动触发解析」两个入口；");
            log.warn("            岗位浏览 / 匹配推荐 / 投递 / 投稿反馈等主链路不受影响。");
            log.warn("  · 解析入口保持 fail-closed：不会带着空 key 去打 AI 接口，");
            log.warn("            而是直接置 parse_status=2 并把原因写进 error_message。");
            log.warn("  · 怎么配：环境变量 DEEPSEEK_API_KEY，或在本机 application.yaml 里覆盖");
            log.warn("            ai.api.api-key（该文件不受版本控制，切勿把 key 写进仓库）。");
            log.warn("================================================================");
            return;
        }

        // 只打长度，不打值。原因见类注释最后那段。
        log.info("ai.api.api-key 已配置（长度 {}，值不显示）：简历 AI 解析可用。", apiKey.trim().length());
    }
}

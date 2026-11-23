package com.smartrecruit.match.support;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 招呼语草稿的<b>硬拦截</b>（T211 / docs/prompts/05-greeting-draft.md）。
 *
 * <p><b>为什么提示词里已经写了"不许出现联系方式"，还要在代码里再拦一遍</b>：
 * 提示词是"请求",正则才是"闸门"。模型偶尔会自作聪明地把简历里的手机号抄进正文
 * （训练数据里"自我介绍"这个体裁本来就爱带联系方式），而这是<b>会把用户隐私
 * 主动递到陌生人手里</b>的错误 —— 一次也不该发生。所以：
 *
 * <pre>
 * 输出命中任意规则 → 丢弃 → 重试一次 → 仍命中 → 返回中性模板（fallback=true）
 * </pre>
 *
 * <p>规则是"宁可误杀"的口径：拦掉的只是一段草稿（用户还能自己改），
 * 放过的却可能是一串真实手机号。
 */
public final class GreetingGuard {

    /** 11 位大陆手机号，前后不许再连着数字（避免把订单号的一段当成手机号）。 */
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 邮箱。 */
    private static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");

    /**
     * 薪资：关键词与数字形态都要拦。
     *
     * <p>只拦"关键词 + 数字"是不够的 —— "20-30K"这种没有"薪资"二字的写法在中文求职语境里
     * 同样是在谈钱，而"不许出现期望薪资"这条规则的本意是"别在第一条消息里谈钱"。
     */
    private static final Pattern SALARY = Pattern.compile(
            "(薪资|薪酬|月薪|年薪|期望薪|工资|待遇|薪水)"
                    + "|(?<!\\d)\\d{1,3}\\s*[-~到至]\\s*\\d{1,3}\\s*[kK千]"
                    + "|(?<!\\d)\\d{1,3}\\s*[kK](?![A-Za-z])"
                    + "|(?<!\\d)\\d{1,3}\\s*[wW万](?![A-Za-z])"
                    + "|(?<!\\d)\\d{3,6}\\s*元");

    /** 微信（含各种绕写）。{@code wx}/{@code vx} 要求独立出现，避免命中英文单词内部。 */
    private static final Pattern WECHAT = Pattern.compile(
            "微信|wechat|weixin|(?<![A-Za-z])(wx|vx|v信|威信|薇信)(?![A-Za-z])",
            Pattern.CASE_INSENSITIVE);

    /** QQ / 扣扣。 */
    private static final Pattern QQ = Pattern.compile("(?<![A-Za-z])qq(?![A-Za-z])|扣扣|企鹅号",
            Pattern.CASE_INSENSITIVE);

    /**
     * 承诺性表述：这几类词在招聘场景里是"骗子话术"的高频特征，
     * 反过来由求职者说出来会显得可疑，而且与我们"不承诺结果"的产品口径冲突。
     */
    private static final Pattern PROMISE = Pattern.compile(
            "保过|包过|保证过|必过|稳过|包offer|包录用|保证录用|百分百通过|内推");

    /**
     * 连续 5 位以上数字：手机号/QQ 的碎片形态。
     *
     * <p>放在最后判定 —— 前面的具体规则先命中时，报出来的原因更有信息量
     * （"命中了手机号"比"有一串数字"更利于排查）。
     */
    private static final Pattern LONG_DIGITS = Pattern.compile("(?<!\\d)\\d{5,}(?!\\d)");

    private static final Map<String, Pattern> RULES = new LinkedHashMap<>();

    static {
        RULES.put("phone", PHONE);
        RULES.put("email", EMAIL);
        RULES.put("salary", SALARY);
        RULES.put("wechat", WECHAT);
        RULES.put("qq", QQ);
        RULES.put("promise", PROMISE);
        RULES.put("long_digits", LONG_DIGITS);
    }

    private GreetingGuard() {
    }

    /**
     * @return 命中的第一条规则名（{@code phone/email/salary/wechat/qq/promise/long_digits}），
     *         全部未命中返回 {@code null}
     */
    public static String detect(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        for (Map.Entry<String, Pattern> entry : RULES.entrySet()) {
            if (entry.getValue().matcher(text).find()) {
                return entry.getKey();
            }
        }
        return null;
    }

    /** 是否应被拦截。 */
    public static boolean blocked(String text) {
        return detect(text) != null;
    }
}

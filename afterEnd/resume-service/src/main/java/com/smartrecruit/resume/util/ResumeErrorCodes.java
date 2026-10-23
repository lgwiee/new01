package com.smartrecruit.resume.util;

/**
 * 简历解析失败的**机器可读**错误码（T105）。
 *
 * <p><b>为什么要单独一套码</b>：解析失败的原因分两类，用户该采取的动作完全不同 ——
 * <ul>
 *   <li><b>文件不是简历</b>（本类 {@link #NOT_RECOGNIZED}）：换一份正确的文件，或直接手工填写；</li>
 *   <li><b>服务/文件本身的问题</b>（AI Key 失效、超时、文件损坏、OCR 语言包缺失…）：
 *       用户什么都不用改，过一会儿重试或找管理员。</li>
 * </ul>
 * 改前两者都只是 {@code parse_status=2} + 一段自由文本，前端<b>无法区分</b>，
 * 只能笼统显示"解析失败"—— 于是"传了一张图片"和"AI Key 过期"看起来是同一件事。
 *
 * <p><b>为什么不是新增一个 parse_status 值</b>：{@code parse_status} 的取值被三处共享 ——
 * 匹配预热（{@code parse_status = 1}）、管理端解析概况
 * （{@code SUM(parse_status = 0/1/2)}，见 ResumeMapper.xml）、前端状态映射。
 * 插一个 3 进去，管理端"总览 = 成功 + 失败 + 解析中"这条恒等式会静默不成立（总数对不上，
 * 但页面上不会有任何报错）。所以状态仍是 {0,1,2}，区分靠这里的码。
 *
 * <p><b>存哪</b>：{@code error_message} 列，格式 {@code 码|人话}。
 * 对外返回前由 {@code ResumeController#decorate} 拆成
 * {@code errorCode} + 干净的 {@code errorMessage}，前端只认 {@code errorCode}，
 * 不必去 split 字符串（脏活只在一个地方做一次）。
 */
public final class ResumeErrorCodes {

    /** 解析跑完了，但结果里一个简历要素都没有 —— 这文件大概率不是简历。 */
    public static final String NOT_RECOGNIZED = "RESUME_NOT_RECOGNIZED";

    /** 码与文本的分隔符。选竖线是因为它不会出现在这些中文文案里。 */
    private static final String SEP = "|";

    private ResumeErrorCodes() {
    }

    /** 拼成 {@code 码|文本} 存库。 */
    public static String wrap(String code, String text) {
        return code + SEP + text;
    }

    /**
     * 取出码；没有码（历史数据、其它失败原因）返回 {@code null}。
     *
     * <p>只认"第一段是纯大写字母/下划线"的形态，避免把 normal 文本里恰好出现的
     * 竖线误当成码。
     */
    public static String codeOf(String stored) {
        if (stored == null) {
            return null;
        }
        int i = stored.indexOf(SEP);
        if (i <= 0) {
            return null;
        }
        String head = stored.substring(0, i);
        return head.matches("[A-Z][A-Z0-9_]{2,40}") ? head : null;
    }

    /** 取出给人看的文本；没有码就原样返回。 */
    public static String textOf(String stored) {
        if (stored == null) {
            return null;
        }
        if (codeOf(stored) == null) {
            return stored;
        }
        return stored.substring(stored.indexOf(SEP) + 1);
    }
}

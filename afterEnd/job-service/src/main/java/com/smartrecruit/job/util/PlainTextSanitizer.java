package com.smartrecruit.job.util;

import java.util.regex.Pattern;

/**
 * 「把用户提交的文本变成纯文本」的唯一实现（T78 ④，R4-2 存储型 XSS 的正解之一）。
 *
 * <p><b>为什么必须有它</b>：T78 之前 {@code JobList.vue:896} 用的是
 * {@code v-html="selectedJob.description..."} —— 只要有人把 {@code <img src=x onerror=...>}
 * 写进岗位描述、并且那条岗位被审核通过进入公开列表，脚本就会在<b>每一个打开列表页的用户</b>
 * 浏览器里执行。那是一条存储型 XSS，而不是"页面显示有点脏"。
 *
 * <p><b>双保险的分工（工单 §0-3 拍板 (a)+(b)）</b>：
 * <ol>
 *   <li><b>本类（后端入库前净化）</b> —— 让<b>库里存的值本身</b>就不含可执行标签。
 *       这样即使将来有人把渲染改回 {@code v-html}、或者被别的端（管理端、导出、接口调用方）读到，
 *       也拿不到一个可解析的标签；</li>
 *   <li><b>前端去 {@code v-html} 改插值</b> —— 渲染层不再解析 HTML。</li>
 * </ol>
 * 两层任一独立成立即可阻断；只做一层时，另一处回归就会重新打开这个洞。
 *
 * <p><b>为什么是"删标签"而不是"转义成实体"</b>：
 * 转义（{@code <} → {@code &lt;}）会让合法文本在页面上显示成字面量 {@code &lt;}
 * —— 因为 Vue 的插值本身还会再转义一次，用户看到的是双重转义后的样子。
 * 而 {@code job.description} 在本项目里<b>本来就是纯文本列</b>（采集端抓下来的是纯文本、
 * 前端也用插值渲染），标签在这条链路上没有任何语义，删掉即可保住可读性：
 * {@code <b>职责</b>} → {@code 职责}。
 *
 * <p><b>三步各自防什么</b>：
 * <ul>
 *   <li>第 1 步删完整标签：挡住 {@code <script>…</script>}、{@code <img … onerror=…>}
 *       这类<b>成对/自闭合</b>的构造（含跨行属性）；</li>
 *   <li>第 2 步删控制字符（保留 {@code \n}/{@code \t}）：挡住用 NUL/退格等字符把标签
 *       拆开绕过第 1 步的写法，同时避免把不可见字符写进库；</li>
 *   <li>第 3 步兜住<b>残缺尖括号</b>：{@code <img src=x onerror=alert(1)}（没有收尾 {@code >}）
 *       第 1 步匹配不到。这类串在插值渲染下无害，但它是"万一被当 HTML 解析就成标签"的形状，
 *       所以把残留的 {@code <}/{@code >} 实体化，做到<b>库里一个裸尖括号都不剩</b>。</li>
 * </ul>
 * 第 3 步只动尖括号、<b>不动 {@code &}</b> —— 否则 "A&B" 会变成 "A&amp;B"（又是一个双重转义的可读性坑）。
 * 代价是极少数合法文本里的 "<"（如 "1<x<5"）会显示成 {@code &lt;}，
 * 这是为"库里不留裸尖括号"付出的、可接受的代价，已在 T78 报告中写明。
 *
 * <p><b>它不负责长度</b>：长度校验在 {@code JobSubmitServiceImpl} 里做（超限直接 400 报错，
 * 不静默截断）。本类只做字符层面的净化，超长与否由调用方决定。
 */
public final class PlainTextSanitizer {

    /**
     * 一个完整的 HTML 标签：从 {@code <} 到最近的一个 {@code >}。
     *
     * <p>{@code DOTALL} 是为了让跨行的属性也能被吃掉（
     * {@code <img\n  src=x\n  onerror=alert(1)>} 这种写法在真实攻击里很常见，
     * 因为很多人写的"过滤"是逐行的）。
     */
    private static final Pattern TAG = Pattern.compile("<[^>]*>", Pattern.DOTALL);

    /**
     * 除 {@code \n}（换行）与 {@code \t}（制表符）以外的控制字符。
     *
     * <p>{@code \p{Cntrl}} 是 Java 的"控制字符"类；这里用交集语法把两个空白符排除，
     * 因为 JD 正文靠换行分点，删掉换行会把正文挤成一坨。
     */
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");

    private PlainTextSanitizer() {
    }

    /**
     * 净化一段"应当是纯文本"的用户输入。
     *
     * @param raw 原始文本，允许为 null
     * @return 净化后的文本（去掉首尾空白）；入参为 null 时返回 null
     */
    public static String sanitize(String raw) {
        if (raw == null) {
            return null;
        }
        String text = TAG.matcher(raw).replaceAll("");
        text = CONTROL.matcher(text).replaceAll("");
        // 兜住残缺尖括号：做完这一步，返回值里不会出现能构成标签的字符组合。
        text = text.replace("<", "&lt;").replace(">", "&gt;");
        return text.trim();
    }
}

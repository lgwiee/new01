package com.smartrecruit.common.collect;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * T147 任务1：采集错误码字典（人话 + 下一步动作）。
 *
 * <h3>为什么放在 common 而不是某个服务里</h3>
 * 这些码<b>两个服务都在产出</b>：
 * <ul>
 *   <li>admin-service 的 {@code CollectorClient} —— 把 HTTP 状态翻成
 *       {@code ACCOUNT_RISK} / {@code UNAUTHORIZED} / {@code RATE_LIMITED} / {@code HTTP_502}
 *       并写进 {@code crawl_task.error_message}；</li>
 *   <li>job-service 的回填 —— {@code CollectorDetailException} 带着采集端的原始码
 *       （数字 9/32/35/36/37 或符号 CAPTCHA 等）。</li>
 * </ul>
 * 只写在一边，另一边就得抄一份，而"两份字典"的失败方式是最恶心的那种：
 * 同一个码在两个页面显示成两句话，用户以为遇到了两个不同的问题。
 *
 * <h3>码的两类形态</h3>
 * 既有数字型（9/32/35/36/37，BOSS 平台包络），也有符号型
 * （{@code CAPTCHA} / {@code STRUCTURE_CHANGED} / …，浏览器采集器本体）。
 * 两者都按 {@code String} 存，<b>大小写不敏感、去空白</b>匹配，避免"36"和"36 "对不上。
 *
 * <h3>未知码兜底（工单硬要求）</h3>
 * {@link #describe(String)} 永远返回非 null：码不在表里时，标题提示"把这条发给开发者"，
 * 原始码原样保留，<b>绝不静默、绝不空白</b>。所以"未映射覆盖率 = 0"不是靠把码穷举完，
 * 而是靠<b>兜底分支本身有内容</b>；表里覆盖的是"能被解释的那批"。
 */
public final class CollectErrorCodes {

    private CollectErrorCodes() {
    }

    /** 字典条目：码 → {中文标题, 一句解释, 建议动作, 是否可重试}。 */
    public static final class Entry {
        private final String code;
        private final String title;
        private final String explanation;
        private final String suggestedAction;
        private final boolean retryable;
        private final boolean unknown;

        Entry(String code, String title, String explanation, String suggestedAction,
              boolean retryable, boolean unknown) {
            this.code = code;
            this.title = title;
            this.explanation = explanation;
            this.suggestedAction = suggestedAction;
            this.retryable = retryable;
            this.unknown = unknown;
        }

        public String getCode() {
            return code;
        }

        public String getTitle() {
            return title;
        }

        public String getExplanation() {
            return explanation;
        }

        public String getSuggestedAction() {
            return suggestedAction;
        }

        /** 是否可重试：风控/登录态/结构变化 = false；限流降温后/网络抖动 = true。 */
        public boolean isRetryable() {
            return retryable;
        }

        /** 是否为未知码（兜底分支）。 */
        public boolean isUnknown() {
            return unknown;
        }

        /** 一行式（日志口径）：{@code 标题（建议动作）}。 */
        public String oneLine() {
            return title + "（" + suggestedAction + "）";
        }
    }

    private static final Map<String, Entry> CODE_MAP = build();

    private static Map<String, Entry> build() {
        Map<String, Entry> m = new LinkedHashMap<>();

        // ── 平台包络数字码（采集端 _CODE_PLAYBOOK / _friendly_error）──
        add(m, "9", "请求太频繁（被限流）",
                "平台判定请求频率过高（BOSS 限频 / 猎聘挑战页）",
                "降低频率，等 5–10 分钟再试；不要并发、不要连点重试", true);
        add(m, "32", "账号被临时封禁",
                "行为模式触发限时封禁（与风控 36 不同，通常是并发/重试惹的）",
                "立即停止采集（含并发与重试），等封禁期结束；期间不要用任何通道访问 BOSS", false);
        add(m, "35", "IP 异常",
                "平台返回 code 35（IP 异常行为）",
                "换网络（手机热点）或休息 30 分钟以上，期间别连点重试——越试封得越久", false);
        add(m, "36", "平台判定风控",
                "账号被风控（AccountRiskError / code 36）",
                "立即停止采集，回官网手动完成安全验证；不要重试", false);
        add(m, "37", "登录态已过期",
                "Bridge / 浏览器 Cookie jar 的登录态失效（stoken 过期）",
                "在装扩展的 Chrome 里重新登录 BOSS 后再采集", false);

        // ── admin-service CollectorClient 自己产出的码（HTTP → 语义）──
        add(m, "ACCOUNT_RISK", "平台判定风控（HTTP 409）",
                "批次被 409 拦下，对应风控码 36/32",
                "停止采集，手动完成安全验证后再试；不要重试", false);
        add(m, "UNAUTHORIZED", "登录态已失效（HTTP 401）",
                "采集端登录态过期，对应 stoken 37",
                "在装扩展的 Chrome 里重新登录 BOSS 后再采集", false);
        add(m, "RATE_LIMITED", "触发限频（HTTP 429）",
                "采集端被限频，对应风控码 9",
                "冷却 5–10 分钟再试；不要连续重试", true);
        add(m, "TIMEOUT", "请求超时",
                "采集端在超时时间内没有返回（详情页较慢）",
                "重试一次；仍超时则把条数降到 5 条以内", true);
        add(m, "EMPTY_RESPONSE", "采集端返回空",
                "接口连通但响应体为空",
                "检查采集端（:8000）是否正常，再重试一次", true);
        add(m, "NO_DESCRIPTION", "取到页面但没有正文",
                "采集端回 ok=true 但 description 为空",
                "把这条原始码发给开发者补解析规则", false);
        add(m, "DETAIL_FAILED", "详情未取到",
                "详情接口返回失败且没带具体码",
                "重试一次；仍失败把原始码发给开发者", true);

        // ── 工单指定覆盖的符号码（浏览器采集器本体，未在仓库内，按预期口径填）──
        add(m, "CAPTCHA", "出现验证码拦截",
                "采集遇到人工验证码",
                "暂停，手动完成验证码或换账号后继续", false);
        add(m, "STRUCTURE_CHANGED", "页面结构变了（采集器需升级）",
                "平台改版，原解析模板失效",
                "停止采集，把这条原始码发给开发者升级采集器", false);
        add(m, "WORKER_RESTARTED", "采集进程被重启",
                "浏览器 / 采集 worker 被重启",
                "重新提交任务即可", true);
        add(m, "EXTENSION_NOT_FOUND", "浏览器扩展没找到",
                "Bridge 扩展缺失或未注入",
                "安装并启用 Bridge 扩展后重试", false);
        add(m, "EXTENSION_OUTDATED", "浏览器扩展版本过旧",
                "Bridge 扩展需要更新",
                "更新扩展到最新版本后重试", false);
        add(m, "DAILY_LIMIT", "今日采集额度已用完",
                "达到每日页数上限（见每日额度「预占-结算」）",
                "明天再来；或用更少的条数重试", false);
        add(m, "NO_MORE_RESULTS", "没有更多结果了",
                "该关键词 / 城市已翻到末页",
                "换关键词或城市；这不是错误，无需重试", true);
        add(m, "PAGE_LOAD_TIMEOUT", "页面加载超时",
                "详情页加载超过阈值",
                "重试一次；仍超时则检查网络", true);
        add(m, "TAB_CLOSED", "采集标签页被关了",
                "浏览器标签页被手动或意外关闭",
                "重新打开采集标签页后重试", true);
        add(m, "BROWSER_REPORT_INVALID", "采集端上报数据异常",
                "实际页数超过预占，或上报结构与预期不符（疑似绕过）",
                "停止，把这条原始码发给开发者排查", false);

        // ── detail 信封返回的符号码（api_server.py 行 880-988）──
        add(m, "NOT_FOUND", "职位不存在或已下线",
                "详情页返回未找到（可能已下架）",
                "无需重试，这条岗位已下架", false);
        add(m, "TEMPLATE_UNKNOWN", "页面模板未知（需升级）",
                "页面取到但四级解析全不中（新模板）",
                "停止，把这条原始码发给开发者补一级解析", false);
        add(m, "BAD_PARAM", "请求参数错误",
                "job_id / security_id 为空",
                "检查请求参数后重试", false);
        add(m, "NETWORK_ERROR", "网络 / 超时",
                "采集端网络异常",
                "检查网络后重试", true);
        add(m, "PLATFORM_ERROR", "平台返回非预期状态码",
                "平台侧异常",
                "稍后重试", true);
        add(m, "AUTH_REQUIRED", "需要登录态",
                "匿名不可取，需先登录",
                "登录后再采集", false);
        add(m, "PLATFORM_DETAIL_NOT_WIRED", "该平台不支持详情采集",
                "智联检索响应自带正文，无需 detail 端点",
                "用 /api/jobs/search 即可，不要为本平台调 detail", false);
        add(m, "EMPTY_OUTPUT", "采集端返回空",
                "采集子进程零输出（多为 Runtime 入口问题）",
                "检查采集端，把这条原始码发给开发者", false);
        add(m, "PARSE_ERROR", "采集端返回无法解析",
                "详情 JSON 解析失败",
                "重试；仍失败把这条原始码发给开发者", false);
        return Collections.unmodifiableMap(m);
    }

    private static void add(Map<String, Entry> m, String code, String title,
                            String explanation, String action, boolean retryable) {
        m.put(key(code), new Entry(code, title, explanation, action, retryable, false));
    }

    private static String key(String code) {
        return code.trim().toUpperCase(Locale.ROOT);
    }

    /** 只读视图（给管理端一次性拉全表用；返回不可修改）。 */
    public static Map<String, Entry> all() {
        return CODE_MAP;
    }

    /**
     * 把原始码翻译成结构化条目；未知码走兜底，绝不为 null。
     *
     * <p>{@code HTTP_502} 这类"带数字的动态码"不逐个登记（状态码有几十个），
     * 但也不该落进"未知"：它们有明确的共同含义 —— 接口返回了一个非预期状态码。
     * 所以这里按前缀识别，标题里带上原状态码。
     *
     * @param rawCode 采集端给的码（数字或符号串，可带空白 / 大小写随意）
     */
    public static Entry describe(String rawCode) {
        if (rawCode == null) {
            return unknownEntry(null);
        }
        String trimmed = rawCode.trim();
        if (trimmed.isEmpty()) {
            return unknownEntry(null);
        }
        Entry e = CODE_MAP.get(key(trimmed));
        if (e != null) {
            return e;
        }
        String upper = key(trimmed);
        if (upper.startsWith("HTTP_")) {
            String status = upper.substring("HTTP_".length());
            return new Entry(trimmed, "接口返回 HTTP " + status,
                    "采集端/采集接口返回了非预期状态码 " + status,
                    "先重试一次；持续出现就把原始码发给开发者", status.startsWith("5"), false);
        }
        return unknownEntry(trimmed);
    }

    /** 未知码兜底：原始码保留，提示发给开发者。 */
    private static Entry unknownEntry(String raw) {
        String shown = (raw == null || raw.isEmpty()) ? "（空）" : raw;
        return new Entry(raw == null ? "" : raw, "未知采集错误",
                "把这条原始码发给开发者排查：" + shown,
                "联系开发者并附上原始码", false, true);
    }
}

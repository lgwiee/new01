package com.smartrecruit.job.platform;

import com.smartrecruit.job.client.CollectorDetailException;

/**
 * 失败的两级语义（T151，沿用 T148 的口径）：<b>整站失败</b> 与 <b>单条跳过</b> 必须分开。
 *
 * <h3>为什么必须分开（这不是洁癖，是账号安全）</h3>
 * <ul>
 *   <li><b>整站失败</b>（风控 409 / 限流 429 / 登录态失效）：<b>立刻停止整批</b>。
 *       已封禁状态下继续发请求只会加重封禁 —— 那是"账号停摆 30 分钟以上"的代价，
 *       由全体用户承担。</li>
 *   <li><b>单条跳过</b>（这条岗位没了 / 正文太短 / 列表没给 security_id）：记下来，
 *       <b>继续处理下一条</b>。把它升级成整批失败，会让一条坏数据废掉一次采集。</li>
 * </ul>
 * 改造前这两级是靠 {@code JobIngestServiceImpl} 里两个 {@code private static} 方法
 * （{@code isRiskControl} / {@code isJobGone}）在<b>catch 块里现场判断</b>的，
 * 而平台适配层没有任何"我失败了，这算哪一级"的表达能力 —— 加平台的人根本不知道
 * 自己该抛什么。现在分类收在这里，scraper 只需<b>照实抛原始异常</b>，
 * 由 {@link #classify(Throwable)} 统一翻译。
 *
 * <h3>为什么这里不做异常类型转换</h3>
 * 一度想定义 {@code PlatformUnavailableException} / {@code ItemSkippedException}
 * 两个新类型让 scraper 抛。放弃的原因很实际：T123 的"是否标记下架"依赖
 * {@link CollectorDetailException} 上的<b>结构化证据</b>（{@code http_status=404} /
 * {@code template=job-expired}）。换成新类型后，证据要么丢，要么得再包一层
 * 让所有既有判定链（{@code isExpiredEvidence} 等）跟着改 —— 那是把一个
 * "分层"改动扩散成"改判定"。所以：<b>异常对象原样上抛，只在这里做分类</b>。
 *
 * <h3>口径与改造前逐字一致</h3>
 * 三个判据的实现是从 {@code JobIngestServiceImpl} 原样搬过来的（含那个
 * "靠文案判断不优雅但代价不对称"的选择），没有放宽也没有收紧 ——
 * T151 是结构重构，<b>不允许顺手改变线上行为</b>。
 */
public final class PlatformFailures {

    /** 失败影响面。 */
    public enum Level {
        /** 整站失败：整批必须停。 */
        WHOLE_SITE,
        /** 单条跳过：记下这一条，继续下一条。 */
        SINGLE_ITEM
    }

    private PlatformFailures() {
    }

    /**
     * 这个异常该按哪一级处理。
     *
     * <p>判据只有一条：<b>是不是"账号/平台正在拒绝我们"</b>。是 → 整站停；
     * 其余（岗位没了、正文太短、参数不全、未知错误）→ 只影响这一条。
     *
     * <p><b>已知缺口（本单不动，如实记录）：</b>采集端 401「登录态失效」目前
     * <b>不算</b>整站失败 —— 改造前就是这样（{@code isRiskControl} 的文案表里没有
     * "登录态失效"）。语义上它确实该整批停（登录没了后面每条都会失败），
     * 但把它加进整站失败会改变线上行为（批次数、明细条数、下架标记都会变），
     * 超出"结构重构"的范围，留给后续工单。
     */
    public static Level classify(Throwable error) {
        // 注册表查不到 / 平台自述"现在不能服务" —— 这不是某一条数据的问题，
        // 继续跑下去每一条都会以同样的方式失败，所以直接算整站级。
        if (error instanceof PlatformUnavailableException) {
            return Level.WHOLE_SITE;
        }
        return isRiskControl(error) ? Level.WHOLE_SITE : Level.SINGLE_ITEM;
    }

    /** 便捷判定：整站失败。 */
    public static boolean isWholeSite(Throwable error) {
        return classify(error) == Level.WHOLE_SITE;
    }

    /**
     * 这个异常是不是"账号已经被风控 / 平台已经在限流"。
     *
     * <p>采集端 {@code BossApiClient#describeCollectorError} 会把 409 / 429 翻译成一句带
     * "风控" / "限流" / {@code ACCOUNT_RISK} / {@code RATE_LIMITED} 的话。用文案判断确实不优雅，
     * 但异常经过两层包装后状态码已经不在对象里了；而判错的代价不对称 ——
     * 误判成风控只是多停一批（可重跑），漏判则会继续往已被封禁的账号上发请求。
     */
    public static boolean isRiskControl(Throwable error) {
        String message = messageOf(error);
        return message.contains("风控") || message.contains("限流")
                || message.contains("ACCOUNT_RISK") || message.contains("ACCOUNT_ANOMALY")
                || message.contains("RATE_LIMITED") || message.contains("HTTP 409")
                || message.contains("HTTP 429");
    }

    /**
     * 这个异常是不是"平台上这条岗位已经没了"（T120）。
     *
     * <p>采集端对"已下线/不存在"回的是 <b>200 + ok=false + error.code=NOT_FOUND</b>
     * （见 api_server 的猎聘分支：只有 RATE_LIMITED / AUTH_REQUIRED 才升成 4xx，
     * 其余一律 200 + ok=false，为的是"不牵连整个批次"）。所以它到 Java 侧是一条
     * {@code IllegalStateException("详情未取到：NOT_FOUND：职位不存在或已下线")}。
     *
     * <p>判它、并记 {@code notFound} 而不是 {@code failed}，与 T113 的口径一致：
     * 岗位下架是数据自然损耗，不是系统故障；混进 failed 会让"失败"这个数字失去报警意义。
     */
    public static boolean isJobGone(Throwable error) {
        String message = messageOf(error);
        return message.contains("NOT_FOUND") || message.contains("不存在或已下线");
    }

    /**
     * 这条失败<b>够不够格</b>去改 {@code job.status}（T123）。
     *
     * <h3>两种"硬证据"，都是采集端结构化给出的（不是我们自己猜的）</h3>
     * <ol>
     *   <li>{@code code == NOT_FOUND} 且 {@code diagnostics.http_status == 404}
     *       —— 链接真的不存在了；</li>
     *   <li>{@code code == NOT_FOUND} 且 {@code diagnostics.template == "job-expired"}
     *       —— 采集端命中了"已下线/暂停招聘"模板。</li>
     * </ol>
     *
     * <p>两种形态实测都存在：{@code job_id=80508611 → http_status=404, template=""}；
     * {@code job_id=80536725 → http_status=200, template="job-expired"}。
     * 只认 404 会让 {@code markedOffline} 恒为 0。
     *
     * <p>扩口没有放松安全：两种证据都是采集端对<b>页面内容本身</b>的判定，
     * 与"我们被封"的形态（挑战页 / 429 / 空响应）互斥；而且"连续 2 条"与
     * "对照探测"这两道闸对两种证据一视同仁。
     *
     * <p>不接受的形态：裸的 {@code IllegalStateException}（证据在包装里丢了）、
     * {@code NOT_FOUND} 但 {@code http_status=200} 且 {@code template} 为空、
     * 以及任何非 NOT_FOUND 的失败 —— 一律只记 notFound，<b>不动数据</b>。
     */
    public static boolean isExpiredEvidence(Throwable error) {
        if (!(error instanceof CollectorDetailException detail) || !detail.hasCode("NOT_FOUND")) {
            return false;
        }
        if (detail.getHttpStatus() != null && detail.getHttpStatus() == 404) {
            return true;
        }
        return "job-expired".equalsIgnoreCase(detail.getPageTemplate());
    }

    /** 把"凭哪条证据判的"拼成人话，写进明细。 */
    public static String evidenceOf(Throwable error) {
        if (!(error instanceof CollectorDetailException detail)) {
            return "证据未知";
        }
        if (detail.getHttpStatus() != null && detail.getHttpStatus() == 404) {
            return "HTTP 404";
        }
        return "过期模板 " + detail.getPageTemplate()
                + (detail.getHttpStatus() == null ? "" : "，HTTP " + detail.getHttpStatus());
    }

    private static String messageOf(Throwable error) {
        if (error == null) {
            return "";
        }
        // 只看本层的 message：改造前的实现就是 e.getMessage()，
        // 不往 cause 里递归 —— 递归会把"被包装的采集端文案"算进来，
        // 让判定结果和改造前不一致。
        return error.getMessage() == null ? "" : error.getMessage();
    }

    /**
     * 平台不可用（整站级）：注册表里没有这个平台、或平台明确表示"现在不能服务"。
     *
     * <p>它的用途只有一个：让"整站失败"在<b>调用点</b>就能被看见，
     * 而不是等 catch 块去猜。判定统一走 {@link #classify(Throwable)}，
     * 所以本类<b>不参与</b> {@code isRiskControl} 的文案匹配（它的 message 里没有那些词）。
     */
    public static class PlatformUnavailableException extends IllegalStateException {

        /** 出问题的平台（规范 key）。 */
        private final String platform;

        public PlatformUnavailableException(String platform, String message) {
            super(message);
            this.platform = platform;
        }

        public String getPlatform() {
            return platform;
        }
    }
}

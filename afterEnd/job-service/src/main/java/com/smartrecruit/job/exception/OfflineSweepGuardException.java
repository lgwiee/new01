package com.smartrecruit.job.exception;

import lombok.Getter;

/**
 * 「下架扫描比例护栏」拒绝执行（T162）。
 *
 * <h3>为什么单开一个异常类型</h3>
 * 拒绝不是"参数写错了"，也不是"服务挂了" —— 它是<b>一次被护栏主动挡下的破坏性操作</b>。
 * 调用方要据此区分三件事：被拒（可以 force 越过）、失败（要修）、成功（有行数）。
 * 若只抛 {@code RuntimeException("超阈值")}，调用链上除了 message 什么都拿不到，
 * 审计日志里就只能记一句人话，记不下"候选多少、在招多少、比例多少"这组证据。
 * 所以异常<b>带着判定的全部输入</b>走，由 Controller / 定时任务按需落日志。
 *
 * <h3>为什么不直接返回一个 {rejected:true} 的 Map</h3>
 * 那样"是否真的改了库"取决于调用方有没有检查那个字段 —— 少检查一次就是一次静默的
 * 全站下架。<b>抛异常 = 强制调用方处理</b>，写库分支在异常抛出点之后根本到不了。
 *
 * <p>响应口径与 {@link OfflineReportException} 一致：<b>HTTP 200 + body.code=409</b>
 * （项目主口径，见 {@code Result.error}），由调用方决定是否再翻成真 HTTP 409。
 */
@Getter
public class OfflineSweepGuardException extends RuntimeException {

    /** 候选数（全量，不是单批 500 的批次长度）。 */
    private final long candidates;

    /** 在招总数（分母）。 */
    private final long totalActive;

    /** 候选 / 在招，保留 3 位小数（0.956 = 95.6%）。 */
    private final double ratio;

    /** 阈值（配置项 {@code app.job.offline-sweep.max-ratio}，默认 0.3）。 */
    private final double threshold;

    /** 天数阈值（沿用请求里的 days，用于审计日志对账）。 */
    private final int days;

    public OfflineSweepGuardException(int days, long candidates, long totalActive,
                                      double ratio, double threshold, String message) {
        super(message);
        this.days = days;
        this.candidates = candidates;
        this.totalActive = totalActive;
        this.ratio = ratio;
        this.threshold = threshold;
    }
}

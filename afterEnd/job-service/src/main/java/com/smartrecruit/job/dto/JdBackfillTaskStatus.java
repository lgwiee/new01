package com.smartrecruit.job.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 回填任务进度（T113 异步化）。
 *
 * <p>前端每 2 秒拿它一次，渲染「已完成 2/5 · 成功 1 · 未找到 1 · 失败 0」。
 * 所有数字都是<b>实时</b>的：处理完一条就 +1，不是等全部跑完才一次性给。
 *
 * <h3>为什么不用 SSE / WebSocket</h3>
 * 一个批次最多几十条、每条的间隔是十几秒 —— 轮询 2 秒一次的代价完全可以忽略，
 * 而长连接会带来心跳、重连、代理超时一整套东西。为一个"几分钟就结束的运维动作"
 * 引入那套复杂度不划算。
 *
 * <h3>任务会过期</h3>
 * 任务只存在<b>内存</b>里（不落库：这是运维快照，不是业务数据），最多保留最近
 * {@code JdBackfillTaskRegistry.MAX_KEPT} 个。查不到时返回 404 而不是空对象 ——
 * 让调用方能区分"任务不存在/已过期"和"任务还在跑但一条都没完成"。
 */
@Data
public class JdBackfillTaskStatus {

    /** running：还在跑；done：跑完了（无论里面几条成功几条失败）；aborted：异常中断。 */
    public static final String RUNNING = "running";
    public static final String DONE = "done";
    public static final String ABORTED = "aborted";

    private String taskId;

    /** {@link #RUNNING} / {@link #DONE} / {@link #ABORTED}。 */
    private String status;

    /** 本批总条数（分母，受理时就定了，不会变）。 */
    private Integer total;

    /**
     * 已处理完的条数（分子）。
     *
     * <p>恒有 {@code done == updated + skipped + notFound + failed + markedOffline} ——
     * 与 {@link JdBackfillResponse} 的五态口径完全一致，两个接口的数字对得上。
     */
    private Integer done;

    private Integer updated;

    private Integer skipped;

    /** 重搜未命中（岗位大概率已下架）。不计入 failed。 */
    private Integer notFound;

    private Integer failed;

    /**
     * 已判为"平台已过期"并<b>落库下架</b>的条数（T123）。
     *
     * <p>与 {@link #notFound} 分开：那个是"没取到、原因未知"，这个是"确定了且已经改库"。
     * 前端把这一项显示成「已下架」并单独计数，别合进"未找到"里 ——
     * 管理员据此判断"这批是不是在撞死号"。
     */
    private Integer markedOffline;

    /** 逐条明细，按处理完成顺序追加；跑的过程中会越来越长。 */
    private List<JdBackfillResponse.Detail> items = new ArrayList<>();

    /** 详情获取方式：per_id / batch_prefix / none（含义见 {@link JdBackfillResponse#getDetailMode()}）。 */
    private String detailMode;

    /** 已发起的定位搜索次数与详情请求条数（边跑边涨）。 */
    private Integer searchCalls;

    private Integer detailCalls;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    /** 已耗时（毫秒）。跑完之前也在变，所以前端能显示"已用时 xx 秒"。 */
    private Long elapsedMs;

    /**
     * 备注。目前只有两种情况会填：
     * <ul>
     *   <li>任务排队中（单线程执行器，前一个任务还没跑完）；</li>
     *   <li>{@code aborted} 时的异常摘要。</li>
     * </ul>
     */
    private String note;
}

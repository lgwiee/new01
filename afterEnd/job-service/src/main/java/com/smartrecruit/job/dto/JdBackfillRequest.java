package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;

/**
 * 存量 JD 批量回填请求（T112/B）。
 *
 * <p><b>两种入参二选一</b>（同时给时以 {@link #jobIds} 为准，因为它更精确 —— 运维排查
 * 某个具体岗位时不该被 {@code source/limit} 的抽样顺序影响）：
 * <ul>
 *   <li>{@code {"jobIds":[1,2,3]}} —— 明确指定几条岗位，按 id 处理；</li>
 *   <li>{@code {"source":"boss","limit":10,"onlyMissing":true}} —— 按来源取一批
 *       「还没有 JD」的岗位（{@code ORDER BY id}，顺序稳定、可复跑）。</li>
 * </ul>
 *
 * <p><b>为什么没有"并发数"参数</b>：这个接口的瓶颈不在本服务，而在 BOSS 的风控
 * —— 并发只会让详情请求撞软限流（code 35/36/32），撞了不是"重试就行"，
 * 而是要停 30 分钟以上。所以串行是<b>设计约束</b>，不做成可调参数。
 */
@Data
public class JdBackfillRequest {

    /**
     * 指定岗位 id。非空时忽略 {@link #source} / {@link #limit} / {@link #onlyMissing}。
     *
     * <p>指定的 id 里已经<b>有</b> JD 的不会覆盖，只会在 details 里标记为
     * {@code skipped} —— 幂等的前提就是"已经有就绝不写"。
     */
    private List<Long> jobIds;

    /** 来源：boss / zhilian / liepin。按来源批量时必填。 */
    private String source;

    /**
     * 单次最多处理多少条。默认 20，上限 50。
     *
     * <p><b>上限不是随便定的</b>：每条岗位至少要打一次搜索（1 页 15 条）+ 最坏 10 次详情，
     * 详情之间采集端自己会等 15~25s。20 条已经是十几分钟量级的同步请求，
     * 再大就该改成后台任务了（本单不做，见类注释里的"不做"清单）。
     */
    private Integer limit;

    /**
     * 是否只取"还没有 JD"的岗位，默认 {@code true}。
     *
     * <p>给 {@code false} 时会把已有 JD 的也查出来，但处理时仍然<b>跳过</b> ——
     * 这个字段只影响"取哪些行"，不影响"会不会覆盖"。两者分开是为了让
     * "我想看看这批里哪些已经有 JD"这种排查需求也能满足，而不必放开覆盖。
     */
    private Boolean onlyMissing;

    /**
     * T113：是否异步执行。<b>默认 {@code true}</b>。
     *
     * <p>默认异步是刻意的：默认行为决定了"没人注意时会发生什么"。
     * 同步模式下这个请求要挂几分钟（5 条实测 344s），任何一次误点都占住一个连接，
     * 而浏览器的 axios 全局超时只有 10 秒 —— 请求早就断了，服务端还在老实跑。
     *
     * <p>给 {@code false} 时走老的同步路径（HTTP 200 + 完整结果），
     * 用于脚本复验与"异步/同步结果对账"。
     */
    private Boolean async;
}

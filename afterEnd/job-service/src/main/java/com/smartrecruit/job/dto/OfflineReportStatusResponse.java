package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 岗位详情页"标注入口"的状态（T107）：{@code GET /api/job/{jobId}/offline-report}。
 *
 * <p><b>为什么要这个只读接口</b>：工单要求页面上有三件事必须<b>一进页面就正确</b>——
 * ① 已经标过的显示「已标注，等待核实」而不是还能再点；
 * ② 当天再点要提示「今天还能标注 N 个」；
 * ③ 被封禁的入口置灰并说明原因。
 * 这三件事都依赖服务端状态，让前端自己算（比如把剩余次数存 localStorage）
 * 会立刻出错：换设备、清缓存、管理员手工解除封禁之后，页面显示的就全是假的。
 */
@Data
public class OfflineReportStatusResponse {

    /** 当前用户是否已经标注过这个岗位。 */
    private boolean reported;

    /** 已有记录的状态（0/1/2/3）；{@code reported=false} 时为 null。 */
    private Integer status;

    /** 已有记录里用户填的原因（回显用）。 */
    private String reason;

    /** 今天还能标几条（= 10 − 今日已用），最小 0。 */
    private Integer remainingToday;

    /** 当前是否处于"禁止标注"状态（当日或永久）。 */
    private boolean banned;

    /** 封禁截止时间（ISO 字符串，前端直接显示）；未封禁为 null。 */
    private String bannedUntil;

    /** true = 永久封禁（9999-12-31）。前端据此把文案从"明天再来"换成"已被限制"。 */
    private boolean bannedForever;

    /** 给用户看的一句话；未封禁时为空。 */
    private String message;
}

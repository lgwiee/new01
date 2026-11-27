package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/** POST /api/apply/inbound/sync 的返回：拉到几条、新建几条、更新几条。 */
@Data
public class ApplyInboundSyncResult {

    /** 采集端返回的条数（含读取失败的条目）。 */
    private int found;

    /** 本次新建的 INBOUND 行数。 */
    private int created;

    /** 撞上已有行、且最后一句有变化而刷新了摘要/来源/时间的行数。 */
    private int updated;

    /** 撞上已有行、内容没变、什么都没写的行数（幂等的直接证据）。 */
    private int unchanged;

    /** 没进队列的条数：采集端单条读取失败，或既没岗位链接又切不出对方/岗位名（无法幂等）。 */
    private int skipped;

    /** 采集端完成时刻。 */
    private String at;

    /** 本次拉到的每一行（新建的 + 已有的）在库里的当前样子。 */
    private List<ApplyQueueView> items = Collections.emptyList();
}

package com.smartrecruit.match.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

/** 设计文档 §2「列表项字段」+ 前端展开理由所需的 scoreDetail。 */
@Data
public class ApplyQueueView {

    private Long id;
    private String title;
    private String company;
    private String city;
    private String salary;
    private Integer score;
    private String reason;
    private List<String> hitSkills = Collections.emptyList();
    private List<String> missSkills = Collections.emptyList();
    private String status;
    private String greeting;
    private String jobUrl;
    private LocalDateTime sentAt;
    private String failReason;

    /** 四分项，来自 reason 的固定前缀；老数据解析不到时四项都是 0。 */
    private ApplyQueueScoreDetail scoreDetail = new ApplyQueueScoreDetail();

    /** 命中我们库里的岗位 id 时为非 null；招呼语可据此复用 T211。 */
    private Long jobId;

    /**
     * 发送回执说明（仅 send 接口返回，不落库）。
     *
     * <p>采集端回 409（24h 内已发过）时，状态按契约置 SENT，但不能让前端误显示
     * "刚刚发送成功"——这里带上"24 小时内已发过：..."的中文说明，其余情况为 null。
     */
    private String sendNote;
}

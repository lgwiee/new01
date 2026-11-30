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

    /**
     * T230：这一行有没有被评分器算过（判据见 {@code ApplyQueueScorer#isScored}）。
     *
     * <p>{@code false} 时页面显示「未评分」、不画四条进度条、排在已评分之后 ——
     * 这时 {@link #score} 里的数字（0 或中性分）**不是评估结果**，不许拿它当分数展示。
     */
    private boolean scored;

    /** T230 来源：SEARCH / INBOUND / IMPORT。 */
    private String source;

    /** T230 「对方说」的最后一句，形如 {@code 滕女士：方便发一份你的简历过来吗}；只有 INBOUND 行有值。 */
    private String inboundSummary;

    /**
     * 「对方找来的」这一行的**对方姓名**（T231 补）。
     *
     * <p>库里没有单独的列：`inbound_summary` 已经是「姓名：最后一句话」，
     * 这里由 `syncInbound` 从采集端条目 / 摘要前缀里取出来放进响应，
     * 免得前端和验收脚本只能自己从摘要里按「：」切。
     */
    private String peerName;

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

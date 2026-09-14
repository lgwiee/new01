package com.smartrecruit.match.scoring.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 单个维度的打分结果：得分 / 满分 / 原因（需求书 4.2 要求每一维都要输出这三样）。
 */
@Data
public class DimensionScore {

    /** 维度键：skill / city / salary / experience / education。 */
    private String key;

    /** 中文标签，前端可直接展示。 */
    private String label;

    private BigDecimal score;

    private int max;

    /** 人类可读的打分理由，必须能追溯到具体数据（如"期望长沙，岗位在长沙岳麓区（前缀命中）"）。 */
    private String reason;
}

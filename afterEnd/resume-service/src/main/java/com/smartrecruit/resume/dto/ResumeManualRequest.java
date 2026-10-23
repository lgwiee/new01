package com.smartrecruit.resume.dto;

import lombok.Data;

/**
 * 手工填写 / 修改简历基础信息（T105）。
 *
 * <p>只覆盖主表的 5 个标量字段，<b>不含</b>教育 / 工作 / 技能这些子表：
 * 那三张表是解析链路的产物，手工填写第一次不负责造它们 —— 硬塞空行只会给
 * 匹配特征添噪声。用户真要补经历，走"传一份真简历重新解析"更靠谱。
 */
@Data
public class ResumeManualRequest {

    /** 必填（后端也校验：姓名为空的简历没有任何展示价值）。 */
    private String fullName;

    private String phone;

    private String email;

    private String expectedCity;

    private String summary;
}

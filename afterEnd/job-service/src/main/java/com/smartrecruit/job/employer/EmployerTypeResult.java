package com.smartrecruit.job.employer;

import java.util.ArrayList;
import java.util.List;

/**
 * 招聘方身份的分类结果。
 *
 * <p>除了最终结论 {@code type}，还带出两类东西：
 * <ul>
 *   <li>{@code evidenceList} —— 命中的<b>全部</b>规则，供"为什么"展开看；</li>
 *   <li>{@code primaryEvidence} —— 与最终结论对应的那条主依据，供列表页一行展示。</li>
 * </ul>
 *
 * <p>顺带把描述里解析出的招聘者姓名 / 职位 / 融资阶段透出：这三项是分类的输入，
 * 一起返回用户才能自己核对"你说他是猎头，我看职位确实写着猎头顾问"。
 */
public class EmployerTypeResult {

    /** 取值见 {@link EmployerTypeConstants} */
    private String type;

    /** 中文标签，如 猎头代招 */
    private String label;

    /** 命中的全部依据（按 外包→人力→猎头→直招 的规则顺序） */
    private List<EmployerEvidence> evidenceList = new ArrayList<>();

    /** 与最终 type 对应的主依据，可能为 null（理论上不会） */
    private EmployerEvidence primaryEvidence;

    /** 描述里解析出的招聘者姓名，如 伊女士 */
    private String recruiterName;

    /** 描述里解析出的招聘者职位，如 猎头顾问 */
    private String recruiterTitle;

    /** 描述里解析出的融资阶段，如 未融资 */
    private String financingStage;

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public List<EmployerEvidence> getEvidenceList() {
        return evidenceList;
    }

    public void setEvidenceList(List<EmployerEvidence> evidenceList) {
        this.evidenceList = evidenceList;
    }

    public EmployerEvidence getPrimaryEvidence() {
        return primaryEvidence;
    }

    public void setPrimaryEvidence(EmployerEvidence primaryEvidence) {
        this.primaryEvidence = primaryEvidence;
    }

    public String getRecruiterName() {
        return recruiterName;
    }

    public void setRecruiterName(String recruiterName) {
        this.recruiterName = recruiterName;
    }

    public String getRecruiterTitle() {
        return recruiterTitle;
    }

    public void setRecruiterTitle(String recruiterTitle) {
        this.recruiterTitle = recruiterTitle;
    }

    public String getFinancingStage() {
        return financingStage;
    }

    public void setFinancingStage(String financingStage) {
        this.financingStage = financingStage;
    }
}

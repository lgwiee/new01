package com.smartrecruit.job.credibility;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条岗位的可信度评估结果。
 *
 * <p>对外暴露的<b>主结论是等级 {@code level}，不是分数</b>。分数只是同等级内的排序依据
 * 与调试信息 —— 理由与 T16 五档设计完全一致：规则累加出来的 78 分与 75 分之间没有
 * 任何可支撑的差异，把"分数"当成精确度量是虚假精度；而"L2 基本可信"是能站得住的表述。
 */
public class CredibilityResult {

    /** L1–L5 */
    private String level;

    /** 等级中文文案，如 信号可疑 */
    private String levelLabel;

    /** 内部排序分 0–100 */
    private int score;

    /** 命中的全部信号（负向与正向都在里面，用 riskLevel 区分） */
    private List<CredibilitySignal> signals = new ArrayList<>();

    /**
     * 硬闸门是否被触发（T23/P2）。true 表示这一档是被"命中高风险信号"压下来的，
     * 不是分数自然算出来的 —— 前端与报告都要能看出这个区别，否则用户会以为
     * 分数和档位对不上是 bug。
     */
    private boolean hardGateApplied;

    /** 闸门触发原因，未触发时为 null。 */
    private String hardGateReason;

    public String getLevel() {
        return level;
    }

    public void setLevel(String level) {
        this.level = level;
    }

    public String getLevelLabel() {
        return levelLabel;
    }

    public void setLevelLabel(String levelLabel) {
        this.levelLabel = levelLabel;
    }

    public int getScore() {
        return score;
    }

    public void setScore(int score) {
        this.score = score;
    }

    public List<CredibilitySignal> getSignals() {
        return signals;
    }

    public void setSignals(List<CredibilitySignal> signals) {
        this.signals = signals;
    }

    public boolean isHardGateApplied() {
        return hardGateApplied;
    }

    public void setHardGateApplied(boolean hardGateApplied) {
        this.hardGateApplied = hardGateApplied;
    }

    public String getHardGateReason() {
        return hardGateReason;
    }

    public void setHardGateReason(String hardGateReason) {
        this.hardGateReason = hardGateReason;
    }
}

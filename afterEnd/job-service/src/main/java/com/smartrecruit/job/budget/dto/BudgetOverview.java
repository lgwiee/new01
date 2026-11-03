package com.smartrecruit.job.budget.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * 管理端"今日额度"的整体视图（T168）：<b>按平台各一份</b> + 顶层旧字段（取 boss）。
 *
 * <h3>为什么要做成"对象包数组"而不是直接返回数组</h3>
 * 改造前这个接口返回的就是一个 {@link BudgetSnapshot} 的扁平对象，前端读的是
 * {@code data.listPagesRemaining} / {@code data.detailPagesLimit}。
 * 直接把 data 换成数组，旧前端会立刻拿到 {@code undefined} —— 页面上的额度条
 * 变成 "undefined/undefined"，比不显示更难看，而且很容易被误读成"额度是 0"。
 *
 * <p>所以这里是<b>加法式变更</b>：
 * <ul>
 *   <li>顶层 {@code listPagesLimit / detailPagesLimit / ...} 保留，值取 <b>boss</b> ——
 *       与改造前完全一致（改造前那个池子主要就是 BOSS 在花）；</li>
 *   <li>新增 {@code platforms[]}，每个平台一条，新前端读它。</li>
 * </ul>
 * 新旧两代前端可以同时工作，不需要"前后端一起发版"这种容易翻车的操作。
 */
@Data
public class BudgetOverview {

    /** 0 = 系统/未识别身份的统一池。 */
    private Long userId;

    /** 额度归属日。 */
    private LocalDate budgetDate;

    /**
     * 顶层这组数字对应的平台 —— 恒为 {@code boss}。
     *
     * <p>显式写出来而不是"你知道它指 boss"：前端把顶层字段和 {@code platforms[]}
     * 混着用时，最容易犯的错就是"以为顶层是合计"。写清楚它只是 boss 那一份。
     */
    private String platform;

    // ---------- 旧字段（= boss 那一份，保持与改造前一致） ----------

    private int listPagesLimit;

    private int detailPagesLimit;

    private int listPagesUsed;

    private int detailPagesUsed;

    private int listPagesRemaining;

    private int detailPagesRemaining;

    private int reservingCount;

    private int unreportedCount;

    private boolean enforcementEnabled;

    // ---------- 新字段：按平台 ----------

    /**
     * 各平台额度，顺序固定 boss / liepin / zhilian。
     *
     * <p>顺序固定的理由：前端按数组渲染额度条，顺序跳来跳去会让人以为
     * "刚才那行猎聘变成智联了"。后端定序 = 前端不必再排一次。
     */
    private List<BudgetSnapshot> platforms;
}

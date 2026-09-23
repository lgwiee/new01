package com.smartrecruit.match.scoring;

import com.smartrecruit.match.dto.SalaryGapView;
import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.ResumeProfile;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 把"薪资维度已经算出来的结论"翻译成结构化字段（T60 / E5）。
 *
 * <h3>为什么是独立一个类，而不是改 {@link MatchScoringEngine}</h3>
 * 工单 §3 要求「不动评分逻辑」。{@code MatchScoringEngine} 是一个 49KB 的大文件，
 * 往它里面加方法等于在评分主流程上动刀；独立成本类后，引擎<b>一个字都没改</b>，
 * E5 的全部新增都在新文件里，回滚也只需删两个文件。
 *
 * <h3>为什么敢说"和打分口径一致"</h3>
 * 本类<b>不自己解析薪资串</b>，而是直接调 {@link MatchScoringEngine#parseSalaryRange} ——
 * 和 {@code scoreSalary()} 用的是<b>同一个函数</b>，所以"150-200元/天 按 21.5 天折月"
 * 这类换算在打分与差距展示里不可能算出两个结果。差距的判定条件
 * （岗位上限 vs 期望下限）也与 {@code scoreSalary()} 中的分支条件逐字对应。
 *
 * <h3>刻意不做的两件事</h3>
 * <ul>
 *   <li>不重算分数：分数仍由引擎产出，这里只描述"为什么是这个方向"；</li>
 *   <li>信息不全时<b>不猜</b>：给 {@code INSUFFICIENT_DATA} + {@code gapAmount=null}，
 *       而不是假设一个默认值把缺口填平。</li>
 * </ul>
 */
public final class SalaryGapAnalyzer {

    private SalaryGapAnalyzer() {
    }

    /**
     * 分析一份简历对一个岗位的薪资差距。
     *
     * @param r 简历画像（取 {@code expectedSalary}）
     * @param j 岗位画像（取 {@code salaryRange}）
     * @return 永不返回 null；两侧都拿不到时返回 {@code INSUFFICIENT_DATA} 视图
     */
    public static SalaryGapView analyze(ResumeProfile r, JobProfile j) {
        SalaryGapView view = new SalaryGapView();

        String jobText = j == null ? null : j.getSalaryRange();
        String expText = r == null ? null : r.getExpectedSalary();
        view.setJobSalaryText(jobText);
        view.setExpectedSalaryText(expText);

        // 与 scoreSalary() 同一个解析函数 —— 同源，才会同结果。
        BigDecimal[] jobRange = MatchScoringEngine.parseSalaryRange(jobText);
        BigDecimal[] expRange = MatchScoringEngine.parseSalaryRange(expText);

        // 能解析出来的那一侧照实填：信息不全时至少让人看清"缺的是哪一边"。
        if (jobRange != null) {
            view.setJobLow(jobRange[0]);
            view.setJobHigh(jobRange[1]);
        }
        if (expRange != null) {
            view.setExpectLow(expRange[0]);
            view.setExpectHigh(expRange[1]);
        }

        if (jobRange == null || expRange == null) {
            view.setDirection(SalaryGapView.INSUFFICIENT_DATA);
            view.setDirectionLabel("薪资信息不完整");
            view.setNeutralDueToIncompleteData(true);
            view.setNote("薪资信息不完整（岗位=" + dash(jobText) + "，期望=" + dash(expText)
                    + "），打分按中性（满分 " + MatchScoreConstants.MAX_SALARY
                    + "）处理；这是「没数据所以不扣分」，不代表薪资匹配");
            return view;
        }

        BigDecimal jobLow = jobRange[0];
        BigDecimal jobHigh = jobRange[1];
        BigDecimal expectLow = expRange[0];
        BigDecimal expectHigh = expRange[1];

        // 判定主轴与 scoreSalary() 完全一致：岗位上限能不能够到期望下限。
        if (jobHigh.compareTo(expectLow) < 0) {
            view.setDirection(SalaryGapView.JOB_BELOW_EXPECTATION);
            view.setDirectionLabel("岗位低于期望");
            view.setGapAmount(expectLow.subtract(jobHigh).setScale(2, RoundingMode.HALF_UP));
            view.setNote("岗位上限 " + plain(jobHigh) + "K 低于期望下限 " + plain(expectLow)
                    + "K，缺口 " + plain(view.getGapAmount()) + "K/月");
            return view;
        }

        if (jobLow.compareTo(expectHigh) > 0) {
            view.setDirection(SalaryGapView.JOB_ABOVE_EXPECTATION);
            view.setDirectionLabel("岗位高于期望");
            view.setGapAmount(jobLow.subtract(expectHigh).setScale(2, RoundingMode.HALF_UP));
            view.setNote("岗位下限 " + plain(jobLow) + "K 高于期望上限 " + plain(expectHigh)
                    + "K，岗位给得比期望高 " + plain(view.getGapAmount()) + "K/月");
            return view;
        }

        view.setDirection(SalaryGapView.NO_CONFLICT);
        view.setDirectionLabel("薪资不冲突");
        view.setGapAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        view.setNote("期望 " + expText + "（下限 " + plain(expectLow) + "K）与岗位 "
                + jobText + "（上限 " + plain(jobHigh) + "K）不冲突");
        return view;
    }

    private static String dash(String v) {
        return v == null || v.isBlank() ? "—" : v;
    }

    /** 去掉无意义的尾随零：15.00 → 15，3.23 → 3.23。 */
    private static String plain(BigDecimal v) {
        if (v == null) {
            return "—";
        }
        return v.stripTrailingZeros().toPlainString();
    }
}

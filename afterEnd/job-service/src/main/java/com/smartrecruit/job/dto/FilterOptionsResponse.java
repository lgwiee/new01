package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;

/**
 * 求职端筛选下拉的选项字典。
 *
 * <p>对应前端 {@code JobList.vue}：它把返回的 city / experience / education
 * 直接用 {@code v-for} 渲染成一排可点的标签，所以这三个必须是**字符串数组**
 * （不是 {label, value} 对象数组），否则标签内容会渲染成 [object Object]。
 *
 * <p>取值口径与 {@code JobQueryRequest} 的字段一一对应，保证选出来的值
 * 能直接作为查询条件回传。
 *
 * <p><b>五项</b>：city / experience / education 是老三项，industry 与 companyScale
 * 是 9-15 补上的（用户诉求：先筛选行业-城市-学历-公司规模）。
 * 筛选维度每多一个，用户就多一层要做决定的东西，所以刻意**不**返回
 * {@code salaryRange}（35 个未归并的原始字符串，纯噪声）和
 * {@code source}（只有 1 个值，等于没得选），理由写在
 * {@code JobServiceImpl#filterOptions}。
 *
 * <p><b>industry / companyScale 现在返回空数组是预期的，不是 bug</b>：
 * job 表这两列虽已建好，但存量 159 行是加列之前采的，值全为 NULL。
 * 落库代码已补齐（JobIngestServiceImpl#convertToJob），新采集的岗位会带上，
 * 滴灌采集跑几轮之后这两个数组自然就有值了。
 * 存量 NULL **不做回填、不编造默认值**——假的行业会让筛选结果不可信。
 */
@Data
public class FilterOptionsResponse {

    /** 行业（job.industry），按岗位数倒序 */
    private List<String> industry;

    /** 城市级筛选项。**不是** job.city 的原值——原值是「城市+区县」拼值，见 JobMapper.selectCityLevels。 */
    private List<String> city;

    /** 经验要求（experience_required） */
    private List<String> experience;

    /** 学历要求（education_required） */
    private List<String> education;

    /**
     * 公司规模（job.company_scale），取值形如 0-20人 / 100-499人 / 10000人以上。
     * 排序按规模档位从小到大，不按字符串字典序（见 JobMapper.selectCompanyScales）。
     */
    private List<String> companyScale;

    /**
     * T19：招聘方身份（企业直招 / 猎头代招 / 人力服务 / 外包驻场）。
     *
     * <p>与上面五项不同，这一项<b>不是从库里 DISTINCT 出来的</b>，而是固定的四类枚举
     * （{@code EmployerTypeConstants.FILTER_LABELS}）：身份是算出来的分类结果，
     * 库里没有这一列，只能按分类器的输出域给全集。
     *
     * <p>顺序 = 可信度由高到低的直觉顺序（直招 → 猎头 → 人力 → 外包）。
     */
    private List<String> employerType;

    /**
     * T19：岗位可信度等级 L1–L5。同样是固定枚举，不是 DISTINCT 结果。
     */
    private List<String> credibilityLevel;

    /**
     * T23/P3：数据来源，取自 {@code SELECT DISTINCT source FROM job WHERE status=1}。
     *
     * <p><b>如实说明：</b>在真实采到智联数据之前，这个数组只有 {@code ["boss"]} 一项。
     * 前端不要因为"只有一个值"就隐藏这一组 —— 等智联数据进来它会自然变成两项，
     * 隐藏逻辑反而会造成"筛选栏突然多一行"的突兀变化。
     */
    private List<String> source;
}

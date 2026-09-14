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
 * <p><b>只有三项是有意的</b>：筛选维度每多一个，用户就多一层要做决定的东西。
 * 原本还返回 {@code salaryRange}（35 个未归并的原始字符串，纯噪声）和
 * {@code source}（只有 1 个值，等于没得选），已移除，理由写在
 * {@code JobServiceImpl#filterOptions}。
 *
 * <p><b>已知的数据缺口（不是改这里能补的）</b>：用户还想要「行业」「公司规模」两个维度，
 * 但 {@code job} 表没有对应列（采集端当初没抓），所以这里给不出来。
 * 补齐链路是：{@code job} 加列 → 采集端入库时填值 → 重新采集 → 再在这里加两个 List 字段。
 * 只加列不重采只会返回空数组，那只是把噪声换成了空白。
 */
@Data
public class FilterOptionsResponse {

    /** 城市级筛选项。**不是** job.city 的原值——原值是「城市+区县」拼值，见 JobMapper.selectCityLevels。 */
    private List<String> city;

    /** 经验要求（experience_required） */
    private List<String> experience;

    /** 学历要求（education_required） */
    private List<String> education;
}

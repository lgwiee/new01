package com.smartrecruit.job.dto;

import lombok.Data;

@Data
public class JobQueryRequest {

    private String keyword;

    /**
     * 一级城市（如 东莞 / 长沙 / 北京）。
     *
     * <p>T72 §3 起前端只回传 {@code CityCatalog} 白名单切出来的**纯城市名**，
     * SQL 侧是前缀匹配 {@code city LIKE '东莞%'}（job.city 存的是「城市+下级地区」拼值）。
     */
    private String city;

    /**
     * T72 §3：二级「下级地区」（如 东莞南城街道 / 长沙岳麓区 / 长沙县）。
     *
     * <p>只有用户在一级城市下又点了一个地区时才会被回传。SQL 侧是一条独立的前缀匹配
     * {@code city LIKE '东莞南城街道%'} —— <b>不与 city 拼接</b>（早期拼过，
     * 在「长沙县」这种值上会拼成 {@code 长沙长沙县} 而查不到，详见 JobMapper.xml）。
     *
     * <p>值域来自 {@code filter-options} 的 {@code districtsByCity}，就是 {@code job.city}
     * 的**原值**（不是切分片段）。前端把它显示成「南城街道」是展示层去前缀的结果，
     * 回传的仍是完整原值。
     */
    private String district;

    private String experience;
    /** T134：薪资档位（5K以下 / 5-10K / 10-15K / 15-25K / 25K以上），SQL 侧按区间匹配。 */
    private String salary;
    private String education;

    /**
     * 行业（job.industry）。命名用 companyScale 而不是 companySize，
     * 与 Job 实体 / JobDetailResponse 保持一致，避免同一含义三个名字。
     */
    private String industry;

    /** 公司规模（job.company_scale），取值形如 100-499人 */
    private String companyScale;

    /**
     * T19：招聘方身份。<b>传的是中文标签</b>（企业直招 / 猎头代招 / 人力服务 / 外包驻场），
     * 与 filter-options 返回的数组元素一致 —— 这样前端回传的就是它展示给用户的那个值，
     * 不需要在前端再维护一张"标签→枚举"的映射表。
     *
     * <p>空值时后端走原有的分页 SQL，行为与 T17 完全一致（见 JobServiceImpl#searchJobs）。
     */
    private String employerType;

    /**
     * T19：岗位可信度等级 L1–L5。
     *
     * <p><b>默认不传 = 返回全部</b>（需求书 §3.4 第 2 条："筛掉可疑"必须是用户主动操作）。
     * 刻意<b>不做</b>"默认隐藏 L4/L5"：那等于替用户决定他不该看某些岗位，
     * 而我们的分级只是信号提示，不是真假判决。
     */
    private String credibilityLevel;

    /**
     * T23/P3：数据来源，精确匹配 job.source（boss / zhilian）。
     *
     * <p>与 industry / companyScale 同口径（精确匹配，不前缀）。
     * 不传时 SQL 不拼接任何条件，行为与加之前完全一致（T17 复验口径）。
     */
    private String source;

    private Integer page;
    private Integer size;

    /**
     * 职位状态：1=有效（已上线）, 0=失效（已下线）。
     * 仅管理端使用——求职端列表固定只看 status=1，不接受这个参数。
     */
    private Integer status;

    // ==================== T107：管理端「有用户标注」筛选与排序 ====================

    /**
     * 只看<b>被用户标注过</b>的岗位（管理端）。
     *
     * <p>判据是"在 {@code job_offline_report} 里出现过"，<b>不看标注状态</b> ——
     * 管理员要找的是"有人报过它下架"的岗位，已经被确认下架的也要能找到
     * （否则"我确认过的那些到底有哪些"就查不出来了）。
     *
     * <p>不传 / {@code false} 时 SQL 不拼任何额外条件，行为与改前<b>逐字一致</b>
     * （这是本单对既有复验口径的承诺）。
     */
    private Boolean hasReport;

    /**
     * 排序方式（管理端）。
     *
     * <p>目前只认一个值：{@code reportCount}（按标注数倒序）。
     * 不传时保持原有排序（采集时间倒序 + id 倒序）。
     *
     * <p>为什么只给一个枚举式的值而不是让前端传任意列名：
     * 这个参数最终会拼进 SQL 的 ORDER BY，接受任意字符串就是一处注入面。
     */
    private String sortBy;

    // ==================== T117：展示层聚合 ====================

    /**
     * 是否把「同城同名」的重复岗位合并成一张卡片（展示层去重，<b>不动数据</b>）。
     *
     * <p><b>默认 true</b>（不传即聚合）：列表页默认不该让用户看到 4 张一模一样的卡。
     * 传 {@code false} 回到改前的逐行行为 —— 这条是**回退开关**，
     * 出问题时改前端一个参数即可，不用回滚代码。
     *
     * <p>聚合键 {@code (source, title, company_name, city)}，详见
     * {@link com.smartrecruit.job.util.JobListAggregator}。
     *
     * <p>用包装类型 {@code Boolean} 而不是 {@code boolean}：要区分"没传"（默认聚合）
     * 和"显式传 false"（不聚合）。用原始类型的话两者都会变成 false，默认值就没了。
     */
    private Boolean dedupe;
}

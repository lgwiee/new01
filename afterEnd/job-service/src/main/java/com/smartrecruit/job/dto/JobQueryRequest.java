package com.smartrecruit.job.dto;

import lombok.Data;

@Data
public class JobQueryRequest {

    private String keyword;

    /**
     * T191：省级行政区全称（如 广东省 / 北京市 / 内蒙古自治区）。
     *
     * <p><b>服务端展开</b>：由 {@code ProvinceCityCatalog.citiesOf} 换成该省的城市集合，
     * 再走现有 {@code city LIKE '城市%'} 的前缀逻辑（见 {@code JobMapper.xml} 的
     * {@code jobMatchConditions}）—— 不是给 job 表加 province 列，也不做全表 UPDATE。
     *
     * <p>与 {@link #city} 同时传入时是 AND 关系：先按省框住，再由城市/地区逐级收窄。
     * 三级联选的前端会同时传这三个参数。
     *
     * <p>不传 / 空串 ⇒ 不拼任何 SQL，行为与 T191 之前<b>逐字一致</b>。
     * 传了但不在 34 个省级行政区里 ⇒ Controller 返回 400，而不是静默展开成空集合
     * （那样会变成「筛了个不存在的省，却返回全量岗位」）。
     */
    private String province;

    /**
     * T191：按<b>平台发布时间</b> {@code published_at} 筛最近 N 天，仅允许 7 / 14 / 30。
     *
     * <p>为什么用 {@code published_at} 而不是 {@code updated_at} / {@code last_seen_at}：
     * 实测 status=1 共 1958 条，后两者「30 天内」都是 1958（全部），拿它们筛等于没筛；
     * {@code published_at} 30 天内 1638 条，才有区分度。
     *
     * <p>条件 {@code published_at >= NOW() - INTERVAL n DAY}；{@code published_at IS NULL}
     * 的行自然不匹配（比较结果为 NULL），如实排除，不做「当作今天」的兜底。
     *
     * <p>其它值（含 0 / 负数 / 31 / 999）由 Controller 返回 400，不悄悄截断、不忽略。
     * 不传 ⇒ 不拼任何 SQL，行为与改前完全一致。
     */
    private Integer publishedWithinDays;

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

    // ==================== T201：搜索相关性「判定 + 标记 + 排序 + 可选筛选」 ====================

    /**
     * T201：搜索范围，决定 WHERE 查哪些列。取值 {@code title / title_company / all}。
     *
     * <p><b>默认 all</b>（不传 / 空串都按 all），也就是改造前的三字段 OR 条件
     * —— 这一条是验收 4「默认结果集与改造前完全一致」的保证，
     * <b>刻意不把默认改成 title</b>：本单不删结果，只给结果加判定和排序。
     *
     * <p>非法值由 {@code JobController#validateT201Params} 返回 400，
     * 不静默回落成 all（静默回落会让调用方以为自己收紧了范围，实际没有）。
     */
    private String keywordScope;

    /**
     * T201：「只看标题命中」开关，<b>默认 false / 不勾 = 全部显示</b>。
     *
     * <p>这是用户主动勾选的<b>可选筛选</b>，不是系统默认删结果。
     * 为 true 时 WHERE 追加 {@code AND title LIKE '%kw%'}；keyword 为空时该参数无效。
     * 它与 {@link #keywordScope} 独立：scope=all 也能只勾这一项。
     */
    private Boolean onlyTitleMatch;

    /**
     * T201：是否透出 {@code filteredReason} 标记（管理端排查用），默认 false。
     *
     * <p><b>只控制字段可见性，不控制行是否返回</b>：无论 true/false，
     * 命中黑名单规则的岗位都照常出现在列表里，一行不少。
     */
    private Boolean includeFiltered;
}

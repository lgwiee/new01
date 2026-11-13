package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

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

    /**
     * 城市级筛选项（**一级**）。
     *
     * <p>T72 §3 起语义收紧为「**纯城市名**」：{@code [长沙, 广州, 东莞, 北京, …]}。
     * 切分由 {@code CityCatalog} 的白名单完成（不再用字符个数正则猜边界），
     * 所以「郑州管」「驻马」「黔东」这三个被切坏的残值不会出现在这里，
     * 「上海长宁」「青岛城阳」「无锡新吴」这类无行政后缀的区名也不会再冒充城市。
     *
     * <p>仍<b>不是</b> {@code job.city} 的原值 —— 原值是「城市+下级地区」无分隔符拼值，
     * 直接 DISTINCT 出来是 136 个值、其中绝大部分是区/镇。
     */
    private List<String> city;

    /**
     * T191：**省级**层，形如
     * {@code [{"name":"广东省","cities":["广州","深圳","东莞"]}, ...]}，固定 34 个省级行政区。
     *
     * <p><b>追加字段，旧字段一个字不动</b>：{@code city}（68 个一级城市）与
     * {@code districtsByCity}（城市 → 区县）保持原样，老前端照常能用两级筛选，
     * 新前端才读这个字段渲染第一行「省」。
     *
     * <p>{@code cities} 只列<b>库里真有在招岗位</b>的城市（详见
     * {@code ProvinceCityCatalog} 的类注释）；暂无数据的省给空数组，前端据此提示，
     * 不渲染一行空气泡、也不让用户点一个必然 0 结果的城市。
     *
     * <p>⚠️ 返回这个新字段必须配合 Redis key 升到 {@code job:filter-options:v2}：
     * 旧 key 里缓存的是没有 {@code provinces} 的旧对象，反序列化后这个字段会是 null，
     * 新前端第一行就空了 —— 而且 TTL 30 分钟，靠等是等不掉的。
     */
    private List<ProvinceOption> provinces;

    /**
     * T192：{@code job.city} <b>原值 → 在招岗位数</b>，例：
     * {@code {"广州天河区": 50, "广州天河": 47, "佛山顺德区": 22, ...}}。
     *
     * <p>口径与 {@code city} / {@code districtsByCity} 完全一致（同一个
     * {@code selectCityValueCounts()}，{@code status=1}），只是把「数」也一并返回，
     * 前端才能在官方区划标签后缀岗位数（广州 304 / 天河区 97）。
     *
     * <p><b>追加字段，旧字段一个字不动</b>：老前端不认识它就当没看见，
     * 仍然用 {@code city} / {@code districtsByCity} 走两级筛选。
     * 前端只把它当计数用，<b>绝不把这里的 key 当标签文字渲染</b> ——
     * 显示名一律取自官方区划表（T192 修的就是把 DB 原值直接铺出来这个病）。
     *
     * <p>⚠️ 与 T191 同理：追加字段必须把 Redis key 升到
     * {@code job:filter-options:v3}，否则旧缓存反序列化后这里会是 null，
     * 而前端退回内置快照，数字会停留在旧快照不再更新。
     */
    private Map<String, Integer> regionCounts;

    /**
     * T72 §3：**二级**「下级地区」，按一级城市分组。
     *
     * <p>形如 {@code {"东莞": ["东莞南城街道","东莞大朗镇"], "长沙": ["长沙岳麓区","长沙县"]}}。
     * 值是 {@code job.city} 的<b>原值</b>（不是"去掉城市前缀"的片段）：前端原样回传成
     * {@code district} 参数即可，SQL 对它做前缀匹配。这么做是为了少一个中间量 ——
     * 早期把「长沙县」切成「长沙」+「县」，前端拿"县"去查必然落空。
     * 前端要显示成「南城街道」，是展示层去前缀的事（剩余不足 2 字时显示原值，
     * 于是「长沙县」还是「长沙县」）。
     *
     * <p><b>为什么一次性全返回，而不是做成 {@code /districts?city=X} 的懒加载接口：</b>
     * 全部数据的规模 = 136 个原值 → 40 个城市 + 约 90 个地区，序列化后不到 3 KB；
     * 而前端选一次城市就多打一次请求，正是 T71 §A 用户点名要避免的"服务器负担"。
     * 一次返回，二级在本地点开，零额外请求。
     *
     * <p>值为空列表的城市（例：数据里只有裸「东莞」这一种写法的城市）不放进本 Map
     * —— 前端据此不渲染二级行，而不是渲染一行空标签。
     */
    private Map<String, List<String>> districtsByCity;

    /** 经验要求（experience_required） */
    private List<String> experience;
    /** T134：薪资 5 档（5K以下 / 5-10K / 10-15K / 15-25K / 25K以上）。 */
    private List<String> salary;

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

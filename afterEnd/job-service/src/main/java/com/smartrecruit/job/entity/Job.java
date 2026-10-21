package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.smartrecruit.job.credibility.CredibilitySignal;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@TableName("job")
public class Job {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("source")
    private String source;

    @TableField("source_url")
    private String sourceUrl;

    @TableField("title")
    private String title;

    @TableField("company_name")
    private String companyName;

    @TableField("city")
    private String city;

    @TableField("salary_range")
    private String salaryRange;

    @TableField("experience_required")
    private String experienceRequired;

    @TableField("education_required")
    private String educationRequired;

    /**
     * 行业（如 互联网 / 电子商务）。
     *
     * <p><b>这是数据缺口，不是代码缺口</b>：采集端当初只抓了 title/company/city/salary/
     * 经验/学历，没有抓行业，所以现有 43 条岗位这一列全是 NULL。
     * 列先建好，等采集端入库时开始填值（并重新采集）之后，筛选自然就有数据了。
     * 在那之前**不要给这个字段编造任何默认值** —— 假的行业会让筛选结果变得不可信。
     */
    @TableField("industry")
    private String industry;

    /**
     * 公司规模（BOSS 的取值形如 0-20人 / 100-499人 / 1000-9999人）。
     * 同 {@link #industry}：列已就位，数据待重新采集。
     */
    @TableField("company_scale")
    private String companyScale;

    @TableField("welfare")
    private String welfare;

    @TableField("description")
    private String description;

    @TableField("raw_text")
    private String rawText;

    @TableField("status")
    private Integer status;

    @TableField("published_at")
    private LocalDateTime publishedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;

    // ==================== T19：计算字段（不落库） ====================
    // 以下字段全部 exist=false：它们由 JobServiceImpl 在**读出来之后**按规则算出来，
    // 不是表里的数据。T19 铁律 5 明确要求"不改表结构、不改动既有数据行"，
    // 所以这里只能用非持久化字段，绝不能加列。
    //
    // 为什么放在 Job 实体而不是另建 VO：/api/job/list 返回的就是 IPage<Job>，
    // 前端卡片要显示身份标签与 L? 徽标；另建 VO 意味着要么改返回类型（破坏 T17 复验），
    // 要么再包一层 DTO 做字段拷贝（239 行数据的无谓转换）。

    /**
     * 招聘方身份：DIRECT / HEADHUNTER / STAFFING / OUTSOURCING / UNKNOWN。
     * 由 {@code EmployerTypeClassifier} 计算，见 T19 需求书 §2。
     */
    @TableField(exist = false)
    private String employerType;

    /** 招聘方身份的中文标签，如 猎头代招。前端直接渲染这个值。 */
    @TableField(exist = false)
    private String employerTypeLabel;

    /**
     * 岗位可信度等级 L1–L5。
     *
     * <p>T92 之前它由 {@code CredibilityEvaluator} 每次请求现算（{@code exist=false}）；
     * 现在落成真实列 {@code job.credibility_level}，入库/回填时算好写进去，
     * 列表与统计<b>直接读</b>。
     *
     * <p><b>仍然是"缓存值"而不是"事实值"</b>：工商核验结论会变（T29），
     * 所以读取时要拿 {@link #credibilityComputedAt} 跟核验缓存的时刻比对，
     * 过期就重算（见 {@code CredibilityPersistenceService}）。
     * 值为 NULL 表示"还没算过"，同样回退到实时计算 —— 所以加列不影响任何老数据。
     */
    @TableField("credibility_level")
    private String credibilityLevel;

    /** 可信度内部排序分（0–100），仅用于同等级内排序与调试，不对外单独解释。 */
    @TableField(exist = false)
    private Integer credibilityScore;

    /**
     * T92：命中信号清单的<b>库内原文</b>（{@code job.credibility_signals}，JSON 列）。
     *
     * <p>用 String 接而不是直接映射成对象：JSON 列在 MySQL 侧是文本协议，
     * 交给 {@code CredibilityPersistenceService} 统一反序列化，
     * 解析失败可以按"没算过"处理，不会让一次坏数据炸掉整个列表。
     */
    @TableField("credibility_signals")
    private String credibilitySignalsJson;

    /**
     * T92：反序列化后的信号清单（非持久化，读库后填充）。
     *
     * <p>与 {@link #credibilitySignalsJson} 分开存，是为了让"统计信号命中数"
     * 不必对同一份 JSON 反复解析；它只在内存中流转，不写回表。
     */
    @TableField(exist = false)
    private List<CredibilitySignal> credibilitySignals;

    /**
     * T92：本行 {@code level / signals} 的计算时刻（{@code job.credibility_computed_at}）。
     *
     * <p>它存在的唯一理由是回答"这份缓存是不是核验之前算的"。
     * 没有它，用户在管理端点了一次工商核验，库里的等级会一直停在旧值 ——
     * 而且不会报错，只会安静地错下去。
     */
    @TableField("credibility_computed_at")
    private LocalDateTime credibilityComputedAt;

    // ==================== T23/P0：数据新鲜度（计算字段，不落库） ====================
    // 与上面同样用 exist=false，理由一致：不改表结构。
    // 只放这两个计算值，不放 createdAt/updatedAt —— 那两个是表里真实存在的列，
    // MyBatis 已经能查出来，再声明一遍反而容易和实际列漂移。

    /**
     * 距<b>采集时间</b>（{@code created_at}）的整天数。
     * 由 {@code FreshnessUtils.daysSinceCollected} 计算 —— T43 起不再看 {@code updatedAt}。
     * 采集时间为空时为 null（<b>不填 0</b>，也<b>不拿 updatedAt 顶替</b> —— 见 FreshnessUtils 的说明）。
     */
    @TableField(exist = false)
    private Integer freshnessDays;

    /** 新鲜度档位：FRESH / AGING / STALE / VERY_STALE / UNKNOWN */
    @TableField(exist = false)
    private String freshnessLevel;
}
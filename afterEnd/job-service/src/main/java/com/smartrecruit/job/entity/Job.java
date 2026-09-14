package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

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
}
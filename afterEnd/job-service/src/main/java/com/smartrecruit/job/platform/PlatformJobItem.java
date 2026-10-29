package com.smartrecruit.job.platform;

import com.smartrecruit.job.dto.BossJobItem;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 跨平台的<b>统一岗位模型</b>（T151，对标 JobSpy 的 {@code JobPost}）。
 *
 * <h3>它解决什么</h3>
 * 改造前"一条岗位"的形状直接就是采集端的 JSON 结构（{@link BossJobItem}）——
 * 那个类里 <b>BOSS 的私有字段</b>（{@code security_id} / {@code boss_name} /
 * {@code boss_active} / {@code greeted}）和通用字段混在一起，猎聘和智联拿到的是
 * 一堆永远为 null 的 BOSS 字段。于是"这条数据到底平台给了什么"没法从类型上看出来，
 * 只能去翻采集端源码。
 *
 * <p>{@code PlatformJobItem} 只保留<b>我们会存进 {@code job} 表的字段</b> +
 * 判重/详情必需的引用键，平台私有字段收在末尾并标注清楚。
 *
 * <h3>字段不是"精简"，是"对齐 {@code job} 表"</h3>
 * {@link #toBossJobItem()} 必须能把每一个字段写回去（见
 * {@code PlatformJobItemTest#字段不丢}）—— 因为现有的入库链路
 * （{@code IngestGuard}、{@code convertToJob}、{@code saveSkills}、JD 取值）
 * 全部消费 {@link BossJobItem}。转换只要漏一个字段，那就是<b>静默的数据丢失</b>：
 * 不报错，只是某一列从此永远是 NULL。
 *
 * <h3>为什么字段名和 {@code Job} 实体不完全一致</h3>
 * 这里刻意保留 {@code companyName} / {@code salaryRaw} 这种"D. 模型视角"的命名
 * （与工单给的名字一致），而不是照抄 {@code BossJobItem.company} / {@code salary}：
 * 后者是<b>采集端 JSON 的形状</b>，前者的对应关系由两个静态适配方法集中声明。
 * 换句话说：平台 JSON 怎么变，只改这两个方法；模型和编排不用动。
 */
@Data
public class PlatformJobItem {

    // ==================== 判重 / 详情必需的引用键 ====================

    /**
     * 平台岗位 ID（落库到 {@code job.source_job_id}，判重第一优先级 T116）。
     * BOSS 与猎聘都是 URL 里那串 id；智联同。
     */
    private String sourceJobId;

    /** 详情页 URL（落库 {@code job.source_url}，也是判重兜底键）。 */
    private String sourceUrl;

    // ==================== 会落进 job 表的字段 ====================

    private String title;
    /** 公司名 → {@code job.company_name} */
    private String companyName;
    private String city;
    private String district;
    /** 薪资原文（如 {@code 15-30K·18薪}）→ {@code job.salary_range} */
    private String salaryRaw;
    private String experience;
    private String education;
    /** JD 正文 → {@code job.jd_text}（T103 起与 {@code description} 分列） */
    private String jdText;
    /** 公司规模 → {@code job.company_scale} */
    private String companyScale;
    /** 融资阶段（BOSS 的 stage）；落进 {@code job.description} 的标签串 */
    private String companyStage;
    private String industry;
    /**
     * 福利标签。
     *
     * <p>刻意<b>保留列表形态</b>而不是先拼成逗号串：落库时 {@code job.welfare}
     * 才拼成 100 字符的串（{@code JobIngestServiceImpl#joinList}），
     * 在这里提前拼会让"标签里带逗号"这类数据的往返变得有损。
     */
    private List<String> welfare;
    private List<String> skills;

    /**
     * 雇主类型（{@code job.employer_type}）。
     *
     * <p>目前<b>所有平台都不返回</b>，这个字段恒为 null —— 它不是"采集端有但没用"，
     * 而是入库后由 {@code EmployerTypeClassifier} 按行业/规模/正文推断出来的。
     * 放在模型里是为了让"这条数据的雇主类型"有一个统一入口，不用等哪天真接了
     * 一个返回雇主类型的平台时再改模型。
     */
    private String employerType;

    /**
     * 发布时间。
     *
     * <p>同样<b>所有平台都不返回</b>（{@code JobIngestServiceImpl#convertToJob} 里
     * 用采集时刻填充 {@code published_at}，注释写得很清楚）。用 String 而不是
     * {@code LocalDateTime}：各平台的原始格式（{@code 今天}、{@code 3天前}、
     * {@code 2026-10-01}）不同，过早把它解析成时间点会把"平台原话"丢掉。
     */
    private String publishTime;

    // ==================== 原始凭证 ====================

    /** 平台原始 JSON（落库 {@code job.raw_text}）。 */
    private String rawText;
    /** 这条数据算哪个来源（落库 {@code job.source}）。 */
    private String source;

    // ==================== 平台私有字段（只有某个平台会给） ====================

    /**
     * BOSS 的加密岗位引用，<b>只能从搜索结果里拿到</b> —— JD 回填的
     * {@code per_id} 路径靠它取详情（T113）。猎聘/智联恒为 null。
     */
    private String securityId;
    private String bossName;
    private String bossTitle;
    private String bossActive;
    private Boolean greeted;

    /**
     * 采集端 JSON（{@link BossJobItem}）→ 统一模型。
     *
     * <p>字段对应关系<b>全部写在这里</b>，别处不许出现 {@code item.getSalary()}
     * 这种"按采集端形状取字段"的写法。
     */
    public static PlatformJobItem fromBossJobItem(BossJobItem item) {
        if (item == null) {
            return null;
        }
        PlatformJobItem out = new PlatformJobItem();
        out.setSourceJobId(item.getJobId());
        out.setSourceUrl(item.getSourceUrl());
        out.setTitle(item.getTitle());
        out.setCompanyName(item.getCompany());
        out.setCity(item.getCity());
        out.setDistrict(item.getDistrict());
        out.setSalaryRaw(item.getSalary());
        out.setExperience(item.getExperience());
        out.setEducation(item.getEducation());
        // BossJobItem.description 是"平台返回的正文"，T103 起它的去向是 jd_text。
        out.setJdText(item.getDescription());
        out.setCompanyScale(item.getScale());
        out.setCompanyStage(item.getStage());
        out.setIndustry(item.getIndustry());
        out.setWelfare(item.getWelfare() == null ? null : new ArrayList<>(item.getWelfare()));
        out.setSkills(item.getSkills() == null ? null : new ArrayList<>(item.getSkills()));
        // employerType / publishTime：采集端不返回，保持 null（见字段注释）。
        out.setRawText(item.getRawText());
        out.setSource(item.getSource());
        out.setSecurityId(item.getSecurityId());
        out.setBossName(item.getBossName());
        out.setBossTitle(item.getBossTitle());
        out.setBossActive(item.getBossActive());
        out.setGreeted(item.getGreeted());
        return out;
    }

    /**
     * 统一模型 → 采集端 JSON 形状。
     *
     * <p>存在的理由：现有入库链路（判重、Guard、字段截断、JD 取值）都建立在
     * {@link BossJobItem} 上，T151 不重写它们，只把"平台差异"挤出编排层。
     * 所以 scraper 出口统一成 {@code PlatformJobItem}，进编排前再转回去 ——
     * <b>转换点只有两处</b>（入库入口、JD 回填入口），比在 2000 行里到处改便宜得多，
     * 也更难改错。
     */
    public BossJobItem toBossJobItem() {
        BossJobItem out = new BossJobItem();
        out.setJobId(sourceJobId);
        out.setSourceUrl(sourceUrl);
        out.setTitle(title);
        out.setCompany(companyName);
        out.setCity(city);
        out.setDistrict(district);
        out.setSalary(salaryRaw);
        out.setExperience(experience);
        out.setEducation(education);
        out.setDescription(jdText);
        out.setScale(companyScale);
        out.setStage(companyStage);
        out.setIndustry(industry);
        out.setWelfare(welfare == null ? null : new ArrayList<>(welfare));
        out.setSkills(skills == null ? null : new ArrayList<>(skills));
        out.setRawText(rawText);
        out.setSource(source);
        out.setSecurityId(securityId);
        out.setBossName(bossName);
        out.setBossTitle(bossTitle);
        out.setBossActive(bossActive);
        out.setGreeted(greeted);
        return out;
    }
}

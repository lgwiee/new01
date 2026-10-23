package com.smartrecruit.job.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.entity.JobSkill;
import com.smartrecruit.job.entity.SkillTag;
import com.smartrecruit.job.entity.SpiderLog;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.service.JobIngestService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 采集入库实现。
 *
 * 去重策略：以职位详情页 URL 的 MD5 作为指纹写入 spider_log，
 * 已存在则跳过（status=0 的重复记录不入 spider_log，只计数）。
 * 这样重复采集同一批职位不会产生脏数据。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobIngestServiceImpl implements JobIngestService {

    /**
     * 「有 JD」的字符数下界（T100）。
     *
     * <p><b>必须与 {@code JobServiceImpl#JD_MIN_LENGTH}（数据质量卡片的口径）同值</b>：
     * 这里是"入库时判断要不要从 raw_text 回退"，那里是"面板上算不算有 JD"。
     * 两处不同值会造出"入库认为有、面板认为没有"的数据 —— 而且不报错，只是数字对不上。
     * 改动时两处一起改。
     */
    private static final int JD_MIN_LENGTH = 80;

    /**
     * description 的截断上限（按字符，不是字节）。
     *
     * <p>列类型是 TEXT（65535 <b>字节</b>），utf8mb4 下汉字最多 4 字节/字；
     * 取 16000 字符（最坏 64000 字节）留出余量，避免 Data too long 把整条入库搞挂。
     */
    private static final int MAX_DESCRIPTION_CHARS = 16000;

    /**
     * 从"非标准 JSON 文本"里抠 {@code "jd": "..."} 的兜底正则。
     *
     * <p>分组 1 是字段值原文（保留 {@code \"}、{@code \n} 这类 JSON 转义），
     * 取出后还要反转义一次。
     */
    private static final Pattern JD_FIELD_PATTERN =
            Pattern.compile("\"jd\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    private final BossApiClient bossApiClient;
    private final JobMapper jobMapper;
    private final JobSkillMapper jobSkillMapper;
    private final SkillTagMapper skillTagMapper;
    private final SpiderLogMapper spiderLogMapper;
    private final ObjectMapper objectMapper;
    /** T92：入库后算好可信度落库。 */
    private final CredibilityPersistenceService credibilityPersistence;
    /** T92：入库后失效筛选项/统计缓存，并 bump 推荐池版本号。 */
    private final JobCacheService jobCache;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IngestResponse ingest(IngestRequest request) {
        List<BossJobItem> items;

        if (request.getRawText() != null && !request.getRawText().isBlank()) {
            // 导入模式：管理端大盘里手工粘贴的爬取结果，不发起网络采集
            items = parseRawText(request.getRawText());
            log.info("导入模式：从粘贴文本解析出 {} 条记录", items.size());
        } else {
            if (request.getQuery() == null || request.getQuery().isBlank()) {
                throw new IllegalArgumentException("搜索关键词不能为空");
            }
            items = bossApiClient.search(request);
            log.info("采集端返回 {} 条，开始入库", items.size());
        }

        // T23/P3：本批数据的来源。取值优先级 显式 source > 采集端给的 source > platform > boss。
        // 关键是"智联的数据绝不能写成 boss" —— 所以 platform 参与兜底，
        // 而不再像以前那样无条件写死 "boss"。
        String resolvedSource = resolveSource(request);

        int inserted = 0;
        int duplicated = 0;
        int failed = 0;
        List<String> failures = new ArrayList<>();
        // T92：本次真正写进去的岗位，最后统一算可信度。
        // 为什么不在循环里逐条算 —— 见下面的 computeAndPersistAll 调用处。
        List<Job> insertedJobs = new ArrayList<>();
        // T102：本批"在列表里出现过"的 URL（新增的也算）。
        // 用来刷新 last_seen_at —— 它是每日下架扫描的唯一输入。
        List<String> seenUrls = new ArrayList<>();

        for (BossJobItem item : items) {
            try {
                if (item.getSourceUrl() == null || item.getSourceUrl().isBlank()) {
                    failed++;
                    failures.add("缺少 source_url: " + item.getTitle());
                    continue;
                }
                seenUrls.add(item.getSourceUrl().trim());

                String urlHash = DigestUtils.md5DigestAsHex(
                        item.getSourceUrl().getBytes(StandardCharsets.UTF_8));

                if (spiderLogMapper.countByUrlHash(urlHash) > 0) {
                    duplicated++;
                    continue;
                }

                Job job = convertToJob(item, resolvedSource);
                jobMapper.insert(job);

                saveSkills(job.getId(), item.getSkills());

                spiderLogMapper.insert(new SpiderLog(urlHash, item.getSourceUrl(), 1));
                insertedJobs.add(job);
                inserted++;

            } catch (Exception e) {
                failed++;
                failures.add(item.getTitle() + " -> " + e.getMessage());
                log.error("职位入库失败: {}", item.getTitle(), e);
            }
        }

        // T102：本批出现过的岗位都算"看到了" —— 刷新 last_seen_at 并清 miss_count。
        // 放在这里而不是循环里逐条 UPDATE：一批 40~100 条，逐条更新就是 40~100 次往返。
        //
        // 只更新 status=1 的行，且**不动 status**：列表里又出现不等于应该自动恢复上线
        // （T102 任务2-4：不自动恢复，避免"今天恢复明天又下架"的抖动）。
        //
        // 失败只 WARN 不回滚：岗位数据已经写进去了，而 last_seen_at 只是下架判定的输入，
        // 下一次采集会再刷一遍。为一个"辅助字段"把整批入库回滚，代价明显不对等。
        if (!seenUrls.isEmpty()) {
            try {
                int touched = jobMapper.touchSeenBySourceUrls(seenUrls, LocalDateTime.now());
                log.info("刷新 last_seen_at：本批出现 {} 条，命中已有在招岗位 {} 条", seenUrls.size(), touched);
            } catch (Exception e) {
                log.warn("刷新 last_seen_at 失败（不影响本次入库）：{}", e.getMessage());
            }
        }

        // T92：可信度预计算放在循环**之后**，而且必须放在技能存完之后。
        //
        // 两个原因，都是硬约束：
        //  1. 上下文（技能数 / 同名岗位数 / spider_log 全集）是全表查询，
        //     放进循环就是"入库 30 条 = 90 次全表扫描"；
        //  2. 更关键的是**算早了会算错**：岗位还没 id、技能还没写，
        //     评估器看到技能数 0 就会命中 NO_SKILL_TAGS，落一个跟实际不符的结论。
        //     这是静默错误 —— 不报错，只是这条岗位的等级从此一直是错的。
        if (!insertedJobs.isEmpty()) {
            credibilityPersistence.computeAndPersistAll(insertedJobs);
        }

        // T92：有岗位真正入库 —— 筛选项（可能多了新城市/新行业）与统计都过期了，
        // 推荐池更必须 bump，否则 match-service 会把"没这批新岗位"的旧结果继续返回。
        // 只有真的插进去了才失效：一次全是重复的采集不该让全站缓存白重建。
        if (inserted > 0) {
            jobCache.evictOnJobChange();
            jobCache.bumpPoolVersion();
        }

        if (!failures.isEmpty()) {
            log.warn("本次入库失败明细: {}", failures);
        }

        log.info("入库完成：拉取 {} 条，新增 {} 条，重复 {} 条，失败 {} 条",
                items.size(), inserted, duplicated, failed);

        return new IngestResponse(items.size(), inserted, duplicated, failed);
    }

    /**
     * 从粘贴文本里提取 JSON 数组。
     *
     * <p>导出的采集结果常混着命令行输出（进度条、日志行等），所以不能直接
     * 拿去反序列化。这里截取第一个 '[' 到最后一个 ']' 之间的内容，
     * 把前后杂质都丢掉。
     */
    private List<BossJobItem> parseRawText(String rawText) {
        int start = rawText.indexOf('[');
        int end = rawText.lastIndexOf(']');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("文本里没找到 JSON 数组，内容需要以 [ 开始、以 ] 结束");
        }

        String json = rawText.substring(start, end + 1);
        try {
            List<BossJobItem> items = objectMapper.readValue(
                    json, new TypeReference<List<BossJobItem>>() {});
            if (items == null || items.isEmpty()) {
                throw new IllegalArgumentException("JSON 数组是空的，没有可入库的记录");
            }
            return items;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON 解析失败：" + e.getOriginalMessage());
        }
    }

    /**
     * 确定本批数据的来源标识。
     *
     * <p>优先级：<b>显式 source &gt; 采集端 item.source &gt; platform &gt; boss</b>。
     *
     * <p>为什么 platform 要参与兜底：T23 之前这里是无条件写 "boss"，
     * 换成智联采集后如果不改，智联抓来的岗位会被标成 boss —— 那是来源造假，
     * 会让"各来源条数"统计、spider_log 溯源、跨平台去重全部失真。
     */
    private static String resolveSource(IngestRequest request) {
        if (request == null) {
            return BossApiClient.PLATFORM_BOSS;
        }
        if (request.getSource() != null && !request.getSource().isBlank()) {
            return request.getSource().trim();
        }
        String platform = request.getPlatform();
        return (platform == null || platform.isBlank()) ? BossApiClient.PLATFORM_BOSS : platform.trim();
    }

    /**
     * raw_text 落库：保留平台原始 JSON，并在末尾附上平台返回的**职位描述正文**（若有）。
     *
     * <p>为什么正文不直接写进 {@code job.description} 列：那一列是 T19 可信度引擎
     * 解析用的**结构化标签串**（`行业：…；规模：…；技能：…`），语义与"职位描述正文"不同，
     * 顶替会破坏 L1–L5 与企业主体/招聘方身份的既有解析。所以正文并存到 raw_text。
     */
    private String mergeRawText(BossJobItem item) {
        String raw = item.getRawText();
        String desc = item.getDescription();
        if (desc == null || desc.isBlank()) {
            return raw;
        }
        String marker = "\n\n--- 职位描述正文（平台返回）---\n";
        return (raw == null ? "" : raw) + marker + desc;
    }

    private Job convertToJob(BossJobItem item, String defaultSource) {
        // 采集端返回的文本长度不可控，逐字段按数据库列宽截断，
        // 否则会出现 "Data too long for column 'welfare'" 这类入库失败。
        Job job = new Job();
        // 单条 item 自带 source 时以它为准（采集端最清楚这条来自哪），
        // 否则用本批的统一来源（见 resolveSource）。
        job.setSource(truncate(item.getSource() != null && !item.getSource().isBlank()
                ? item.getSource() : defaultSource, 30));
        job.setSourceUrl(item.getSourceUrl());
        job.setTitle(truncate(item.getTitle(), 100));
        job.setCompanyName(truncate(item.getCompany(), 50));
        job.setCity(truncate(buildCity(item), 20));
        job.setSalaryRange(truncate(item.getSalary(), 30));
        job.setExperienceRequired(truncate(item.getExperience(), 30));
        job.setEducationRequired(truncate(item.getEducation(), 30));
        // 采集端给的 key 叫 scale（BOSS 的 brandScaleName），落库列叫 company_scale，
        // 只在这一层做名字映射——不改 DTO 字段名，否则导入模式解析历史 JSON 会丢值。
        job.setIndustry(truncate(item.getIndustry(), 50));
        job.setCompanyScale(truncate(item.getScale(), 30));
        job.setWelfare(truncate(joinList(item.getWelfare()), 100));
        job.setDescription(resolveDescription(item));
        job.setRawText(mergeRawText(item));
        job.setStatus(1);
        // T102：新入库 = 刚刚在列表里被看到过，下架判定的起算点就从这一刻开始。
        job.setLastSeenAt(LocalDateTime.now());
        job.setMissCount(0);

        LocalDateTime now = LocalDateTime.now();
        // 采集端不返回发布时间，这里用采集时刻填充。
        // 否则 published_at 全为 NULL，列表按它倒序排等于没排。
        job.setPublishedAt(now);
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        return job;
    }

    /**
     * job 表没有 district 字段，这里把城市与区县合并到 city。
     * 注意 BOSS 的区县名常常已经带城市前缀（如 城市"长沙" + 区县"长沙县"），
     * 直接拼接会得到"长沙长沙县"，所以区县已包含城市名时只取区县。
     */
    private String buildCity(BossJobItem item) {
        String city = item.getCity() == null ? "" : item.getCity().trim();
        String district = item.getDistrict() == null ? "" : item.getDistrict().trim();

        if (district.isEmpty()) {
            return city;
        }
        if (city.isEmpty() || district.startsWith(city)) {
            return district;
        }
        return city + district;
    }

    /**
     * 用结构化信息拼一段摘要（30~50 字）。
     *
     * <p>搜索结果本身不含 JD 正文，这是**兜底摘要**，不是 JD。
     * T100 起它只是"候选值"：{@link #resolveDescription} 发现它过短时，
     * 会改用 {@code raw_text.jd} 的正文。
     */
    private String buildDescription(BossJobItem item) {
        StringBuilder sb = new StringBuilder();
        appendIfNotBlank(sb, "行业", item.getIndustry());
        appendIfNotBlank(sb, "规模", item.getScale());
        appendIfNotBlank(sb, "融资阶段", item.getStage());
        appendIfNotBlank(sb, "招聘者", item.getBossName());
        appendIfNotBlank(sb, "职位", item.getBossTitle());
        appendIfNotBlank(sb, "技能", joinList(item.getSkills()));
        return sb.toString();
    }

    /**
     * description 的最终值（T100 增加 {@code raw_text.jd} 回退）。
     *
     * <p><b>为什么要回退</b>：猎聘采集把 JD 正文塞在 {@code raw_text} 里
     * （{@code {"jd": "岗位职责…", "job": {...}}}），而 {@link #buildDescription}
     * 只能拼出 30~50 字的结构化摘要。结果：{@code source=liepin} 的 478 条里
     * description 没有一条 ≥80 字，数据质量面板显示「猎聘 JD 0%」——
     * 数据其实在库里，只是放错了列。
     *
     * <p><b>回退是有条件的</b>，不是无条件覆盖：
     * <ol>
     *   <li>现拼的摘要为空或字符数 &lt; {@link #JD_MIN_LENGTH}（即"过短，不足以算有 JD"）；</li>
     *   <li>且 {@code raw_text} 里真的能取到 jd 正文。</li>
     * </ol>
     * 两条都满足才顶替；否则保留摘要 —— 这样 BOSS 那种"摘要有内容"的来源行为完全不变。
     *
     * <p><b>raw_text 本身一个字节都不改</b>：它是原始凭证，清洗只写 description。
     */
    private String resolveDescription(BossJobItem item) {
        String summary = buildDescription(item);
        boolean tooShort = summary == null || summary.trim().length() < JD_MIN_LENGTH;
        if (!tooShort) {
            return summary;
        }
        String jd = extractJdFromRawText(item.getRawText());
        if (jd == null || jd.isBlank()) {
            return summary;
        }
        return truncate(jd, MAX_DESCRIPTION_CHARS);
    }

    /**
     * 从 raw_text 里取 JD 正文（T100）。
     *
     * <p>两种形态都要兼容：
     * <ul>
     *   <li>猎聘：<b>单个对象</b> {@code {"jd": "...", "job": {...}}}；</li>
     *   <li>BOSS：<b>数组</b> {@code [{...}, {...}]}，通常没有 jd —— 返回 null，原逻辑不受影响。</li>
     * </ul>
     *
     * <p>先按 JSON 解析、失败再走正则：{@link #mergeRawText} 会在原始 JSON 末尾追加
     * "--- 职位描述正文 ---" 一段纯文本，那种 raw_text 已经不是合法 JSON，
     * 但里面的 jd 字段仍然有效 —— 正则兜住这一种。
     */
    private String extractJdFromRawText(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        String text = rawText.trim();
        try {
            JsonNode root = objectMapper.readTree(text);
            JsonNode jd = root.path("jd");
            if (jd.isTextual() && !jd.asText().isBlank()) {
                return jd.asText();
            }
        } catch (Exception ignore) {
            // 不是合法 JSON（被追加过正文 / 被截断），交给下面的正则
        }
        Matcher matcher = JD_FIELD_PATTERN.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        // JSON 里是字面 \n、\" 两个字符，还原成真实字符再入库，
        // 否则用户看到的是 "岗位职责：\n1、…" 这种带转义符的原文。
        String unescaped = matcher.group(1)
                .replace("\\r\\n", "\n").replace("\\n", "\n")
                .replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\");
        return unescaped.isBlank() ? null : unescaped;
    }

    private void appendIfNotBlank(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(label).append("：").append(value.trim());
        }
    }

    /**
     * 技能落库：skill_tag 不存在则创建，再写 job_skill 关联。
     */
    private void saveSkills(Long jobId, List<String> skills) {
        if (jobId == null || skills == null || skills.isEmpty()) {
            return;
        }

        // 注意：这里必须按 skill_id 去重，不能只按名称去重！
        //
        // 实测踩坑：BOSS 返回的技能里同时有 "AI" 和 "ai"，字符串不相等，
        // 按名称去重会放行两条；但 MySQL 的 utf8mb4_0900_ai_ci 排序规则
        // **大小写不敏感**，SELECT tag_name='ai' 会命中已插入的 'AI'，
        // 于是两个名字解析出同一个 skill_id，再插 job_skill 就撞
        // uk_job_skill(job_id, skill_id) 报 Duplicate entry '45-65'。
        //
        // 按 skill_id 去重可以天然覆盖大小写、首尾空白、超长截断等所有
        // "名字不同但落库后同一个" 的情况。
        Set<Long> uniqueSkillIds = new LinkedHashSet<>();
        for (String skill : skills) {
            if (skill == null || skill.isBlank()) {
                continue;
            }
            // skill_tag.tag_name 为 varchar(30)，超长截断避免入库报错
            uniqueSkillIds.add(findOrCreateSkillTag(truncate(skill, 30)));
        }

        for (Long skillId : uniqueSkillIds) {
            JobSkill jobSkill = new JobSkill();
            jobSkill.setJobId(jobId);
            jobSkill.setSkillId(skillId);
            jobSkill.setWeight(1);
            jobSkillMapper.insert(jobSkill);
        }
    }

    private Long findOrCreateSkillTag(String name) {
        SkillTag exist = skillTagMapper.selectOne(
                Wrappers.<SkillTag>lambdaQuery()
                        .eq(SkillTag::getTagName, name)
                        .last("LIMIT 1"));

        if (exist != null) {
            return exist.getId();
        }

        SkillTag tag = new SkillTag();
        tag.setTagName(name);
        tag.setCategory("boss");
        skillTagMapper.insert(tag);
        return tag.getId();
    }

    private String joinList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return String.join("、", values);
    }

    /**
     * 按数据库列宽截断，防止采集到的长文本把整条记录写崩。
     * 按字符数截断（不是字节），中文不会被切坏。
     */
    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}

package com.smartrecruit.job.service.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.JdBackfillRequest;
import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillTarget;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.platform.PlatformScraperRegistry;
import com.smartrecruit.job.platform.collector.BossPlatformScraper;
import com.smartrecruit.job.platform.collector.LiepinPlatformScraper;
import com.smartrecruit.job.platform.collector.ZhilianPlatformScraper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * T165：智联补 JD 走<b>本地从 raw_text 提取</b>，一条平台请求都不发。
 *
 * <h3>这组断言锁的是什么</h3>
 * <ol>
 *   <li><b>零请求</b>（{@code detailCalls=0}、{@code searchCalls=0}、{@code bossApiClient} 一次没碰）——
 *       智联的 {@code /api/c/jobs/{id}/info} 已 404，求职者侧要签名；而且那条路挂着
 *       {@code ExpiredOfflineGuard}，404 的假 notFound 会把在招岗位误标下架且不可逆。
 *       所以"有没有偷偷发请求"必须是断言，不能靠读代码相信。</li>
 *   <li><b>两条提取口径都真的能取到正文</b>：合法 JSON 走
 *       {@code jobDetailData.position.desc.description}；非 JSON 走
 *       {@code --- 职位描述正文（平台返回）---} 标记之后的文本。</li>
 *   <li><b>标记缺失返回 null、绝不拿整条 raw_text 冒充</b>（工单明令）。
 *       这条最容易在实现里被"优化"掉：反正 raw_text 里有字，塞进去就不空了。</li>
 *   <li><b>幂等 / 不降级覆盖</b>：写 0 行记 skipped；已有合格 JD 的行连 raw_text 都不读。</li>
 * </ol>
 *
 * <p>真实数据验收（448 条 → 440 条入库、覆盖率 82/530 → 522/530）见 {@code sql/t165_report.md}；
 * 这里只锁代码行为，不连库、不出网。
 */
@ExtendWith(MockitoExtension.class)
class JdBackfillT165Test {

    @Mock
    private CrawlBudgetService crawlBudgetService;
    @Mock
    private BossApiClient bossApiClient;
    @Mock
    private JobMapper jobMapper;
    @Mock
    private JobSkillMapper jobSkillMapper;
    @Mock
    private SkillTagMapper skillTagMapper;
    @Mock
    private SpiderLogMapper spiderLogMapper;
    @Mock
    private CredibilityPersistenceService credibilityPersistence;
    @Mock
    private JobCacheService jobCache;
    @Mock
    private DetailPacer detailPacer;
    @Spy
    private JdBackfillTaskRegistry taskRegistry = new JdBackfillTaskRegistry();
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    @Mock
    private PlatformScraperRegistry scraperRegistry;

    @InjectMocks
    private JobIngestServiceImpl service;

    @BeforeEach
    void wireScraperRegistry() {
        // 用真的注册表：智联必须真的解析出 DetailCapability.NONE，
        // 否则"分流到本地提取"这件事在这组测试里就变成假的（mock 成什么都行）。
        PlatformScraperRegistry real = new PlatformScraperRegistry(List.of(
                new BossPlatformScraper(bossApiClient, detailPacer),
                new LiepinPlatformScraper(bossApiClient, detailPacer),
                new ZhilianPlatformScraper(bossApiClient)));
        lenient().when(scraperRegistry.require(any())).thenAnswer(inv -> real.require(inv.getArgument(0)));
    }

    /** 平台返回的正文（≥80 字，isJdLike 的长度条件即可放行，不必命中关键词）。 */
    private static final String DESC = "工作内容：负责公司内部管理系统的日常维护与功能迭代，"
            + "配合业务部门梳理需求并输出技术方案；参与代码评审，保证交付质量；"
            + "任职要求：熟悉 Java、Spring Boot、MySQL，有良好的沟通与文档习惯。";

    private static final String MARKER = "--- 职位描述正文（平台返回）---";

    @Test
    @DisplayName("T165-1 合法 JSON：从 jobDetailData.position.desc.description 取正文，零请求")
    void jsonBranchExtractsZhilianDescriptionWithoutAnyRequest() {
        String raw = "{\"jobId\":\"CC1\",\"name\":\"Java开发\","
                + "\"jobDetailData\":{\"position\":{\"desc\":{\"description\":\"" + DESC + "\"}}}}";
        given(jobMapper.selectJdBackfillBySource("zhilian", true, 80, 10))
                .willReturn(List.of(zhilian(901L)));
        given(jobMapper.selectRawTextById(901L)).willReturn(raw);
        given(jobMapper.backfillJdFromRawById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request("zhilian", 10));

        // ① 零请求：本单的全部意义
        assertEquals(0, response.getDetailCalls(), "本地提取不许产生详情调用");
        assertEquals(0, response.getSearchCalls(), "本地提取不许产生搜索调用");
        verify(bossApiClient, never()).search(any(), anyString());
        verify(bossApiClient, never()).detailBySecurityId(anyString());
        // ② 也不许占详情页额度（预占口径按"真的会出网"的条数算）
        verify(crawlBudgetService, never()).reserve(any());

        // ③ 真的写进去了，且来源是 raw_fallback
        assertEquals(1, response.getUpdated());
        assertEquals("local_raw_text", response.getDetailMode());
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(jobMapper).backfillJdFromRawById(eq(901L), text.capture(), eq("raw_fallback"), eq(80));
        assertEquals(DESC, text.getValue().trim());
        assertFalse(text.getValue().contains("jobDetailData"), "写进 jd_text 的必须是正文，不是报文");
    }

    @Test
    @DisplayName("T165-2 非 JSON：取「职位描述正文（平台返回）」标记之后的文本，不含报文")
    void markerBranchTakesTextAfterMarkerOnly() {
        // 形态与库里那 445 行一致：原始 JSON（被截断/追加后已不合法）+ 换行 + 标记 + 正文
        String raw = "{\"jobId\":\"CC2\",\"jobDetailData\":{\"position\":{\"desc\":{}}},"
                + "\"truncated\":true\n\n" + MARKER + "\n" + DESC;
        given(jobMapper.selectJdBackfillBySource("zhilian", true, 80, 10))
                .willReturn(List.of(zhilian(902L)));
        given(jobMapper.selectRawTextById(902L)).willReturn(raw);
        given(jobMapper.backfillJdFromRawById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request("zhilian", 10));

        assertEquals(1, response.getUpdated());
        assertEquals(0, response.getDetailCalls());
        assertEquals(0, response.getSearchCalls());
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(jobMapper).backfillJdFromRawById(eq(902L), text.capture(), eq("raw_fallback"), eq(80));
        assertEquals(DESC, text.getValue(), "正文必须是标记之后的那一段（前后空白已 trim）");
        assertFalse(text.getValue().contains(MARKER), "标记本身不能写进正文");
        assertFalse(text.getValue().startsWith("{"), "报文前缀不能混进正文");
    }

    @Test
    @DisplayName("T165-3 标记缺失：返回 null（不拿整条 raw_text 冒充），记 failed 且不写库")
    void missingMarkerYieldsNullInsteadOfWholeRawText() {
        // 一段很长、有正文感的报文，但既没有 jd 字段、也没有 jobDetailData、也没有标记。
        // 长度远超 80 —— 如果实现里"取不到就用整条 raw_text"，这里会假通过。
        String raw = "{\"jobId\":\"CC3\",\"payload\":\"" + DESC + DESC + "\"}";
        given(jobMapper.selectJdBackfillBySource("zhilian", true, 80, 10))
                .willReturn(List.of(zhilian(903L)));
        given(jobMapper.selectRawTextById(903L)).willReturn(raw);

        JdBackfillResponse response = service.backfillJd(request("zhilian", 10));

        assertEquals(0, response.getUpdated());
        assertEquals(1, response.getFailed());
        assertEquals(0, response.getNotFound(), "一条请求都没发，平台没说岗位没了 —— 不能记 notFound");
        verify(jobMapper, never()).backfillJdFromRawById(any(), anyString(), anyString(), anyInt());
        assertTrue(response.getDetails().get(0).getError().contains("标记"),
                "失败原因要指出是标记缺失，而不是笼统的'没取到'");
    }

    @Test
    @DisplayName("T165-4 幂等：写入 0 行记 skipped，已有合格 JD 的行连 raw_text 都不读")
    void zeroRowUpdateIsSkippedAndExistingJdIsNeverTouched() {
        // 第二条是"已经有 836 字 JD"的行：它在第一道闸就被 skipped，不该读 raw_text。
        JdBackfillTarget done = zhilian(904L);
        done.setJdLen(836);
        given(jobMapper.selectJdBackfillBySource("zhilian", true, 80, 10))
                .willReturn(List.of(zhilian(905L), done));
        given(jobMapper.selectRawTextById(905L)).willReturn(MARKER + "\n" + DESC);
        // 写入 0 行 = 处理期间已被补过 / 它是 detail（SQL 里的两个条件拦下的）→ skipped
        given(jobMapper.backfillJdFromRawById(any(), anyString(), anyString(), anyInt())).willReturn(0);

        JdBackfillResponse response = service.backfillJd(request("zhilian", 10));

        assertEquals(0, response.getUpdated());
        assertEquals(2, response.getSkipped(), "一条是'已有 JD'，一条是'写入 0 行'");
        assertEquals(0, response.getFailed());
        verify(jobMapper, never()).selectRawTextById(904L);
        verify(jobMapper, never()).backfillJdFromRawById(eq(904L), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("T165-5 短正文不过质量门：记 failed（不写库），且不许每批重写同一行")
    void shortDescriptionIsRejectedByQualityGate() {
        // 真实样本 id=333 的正文就长这样：62 字，但**含关键词"职位描述"**。
        // isJdLike 命中关键词时不看长度，所以它会"像 JD"—— 如果这里只判 isJdLike，
        // 这 62 字就会被写进 jd_text，而下一批的取数条件是 CHAR_LENGTH(jd_text) < 80，
        // 于是它被反复选中、反复重写，实测表现为"每批 updated=1，第二次 updated=0 永不成立"。
        // 这条用例锁的就是那个 bug。
        String shortDesc = "职位描述\n兼职，小时工，后厨帮厨（冒菜店，外卖打包员）25元一小时，上午8点左右到12点左右。";
        assertTrue(shortDesc.contains("职位描述") && shortDesc.length() < 80,
                "样本必须同时满足：命中关键词、且长度不足 80 —— 这才是那个坑的形状");
        given(jobMapper.selectJdBackfillBySource("zhilian", true, 80, 10))
                .willReturn(List.of(zhilian(906L)));
        given(jobMapper.selectRawTextById(906L)).willReturn(MARKER + "\n" + shortDesc);

        JdBackfillResponse response = service.backfillJd(request("zhilian", 10));

        assertEquals(1, response.getFailed());
        assertEquals(0, response.getUpdated());
        assertEquals(0, response.getNotFound());
        verify(jobMapper, never()).backfillJdFromRawById(any(), anyString(), anyString(), anyInt());
    }

    // ==================== 辅助 ====================

    private static JdBackfillRequest request(String source, int limit) {
        JdBackfillRequest request = new JdBackfillRequest();
        request.setSource(source);
        request.setLimit(limit);
        request.setOnlyMissing(true);
        return request;
    }

    private static JdBackfillTarget zhilian(long id) {
        JdBackfillTarget target = new JdBackfillTarget();
        target.setId(id);
        target.setSource("zhilian");
        target.setTitle("Java开发工程师");
        target.setCity("长沙");
        target.setCompanyName("某某科技");
        target.setSourceUrl("https://sou.zhaopin.com/job/" + id);
        target.setSourceJobId("CC" + id);
        target.setJdLen(0);
        return target;
    }
}

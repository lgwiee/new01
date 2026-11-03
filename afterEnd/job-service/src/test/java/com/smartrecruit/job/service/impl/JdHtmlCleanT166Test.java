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
import static org.mockito.Mockito.verify;

/**
 * T166：JD 正文里的 HTML 标签在<b>提取层</b>被洗成纯文本，用户不再看到字面 {@code <div>}。
 *
 * <h3>这组断言锁的是什么</h3>
 * <ol>
 *   <li><b>只删标签、不吃正文</b>：块级标签转换行，其余剥掉，正文文字一个字不能少
 *       （长度非缩水断言用真实 137 字样本，见 T166-6）；</li>
 *   <li><b>列表不粘连</b>：{@code <ol><li>} 只剥不留会把条目粘成一坨 —— 那是比标签更糟的损失，
 *       所以 {@code <li>} 必须也转换行（T166-2）；</li>
 *   <li><b>幂等</b>：{@code f(f(x)) == f(x)}。一次性回填"跑第二次 updated=0"能不能成立，
 *       全靠这条（T166-5）；</li>
 *   <li><b>清洗真的接在提取链上</b>：不是写了个函数没人调 —— T166-8 走
 *       {@code backfillJd} 的本地提取分支，断言写进 mapper 的文本已无标签；</li>
 *   <li><b>不误伤正文里的半角尖括号</b>（{@code 年龄<35} 这种），T166-7。</li>
 * </ol>
 *
 * <p>真实数据验收（144 行脏 → 0 行、抽 5 行 before/after）见 {@code sql/t166_report.md}；
 * 这里只锁代码行为，不连库、不出网。
 */
@ExtendWith(MockitoExtension.class)
class JdHtmlCleanT166Test {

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
        PlatformScraperRegistry real = new PlatformScraperRegistry(List.of(
                new BossPlatformScraper(bossApiClient, detailPacer),
                new LiepinPlatformScraper(bossApiClient, detailPacer),
                new ZhilianPlatformScraper(bossApiClient)));
        lenient().when(scraperRegistry.require(any())).thenAnswer(inv -> real.require(inv.getArgument(0)));
    }

    /** 库里 id=319 的真实形态（137 字，只把尾部截短）：div 连着 div，中间是正文。 */
    private static final String REAL_DIV_SAMPLE = "扫地机器人一类<div>  试用期3000+提成 次月4500-10000</div>"
            + "<div>  休一个15-17元</div><div>  8：30-20：00 </div>"
            + "<div>  1个月左右的熟练期 前期会有人教</div><div>  无经验要求 缴纳社保</div>";

    /** 库里 id=303 的尾部：标签独占一行，正文在标签之外。 */
    private static final String REAL_MULTILINE_SAMPLE = "岗位要求：\n1. 技校学历以上；\n2. 有电工操作上岗证优先；\n"
            + "<div>  \n职位福利：五险一金、加班补助、带薪年假  \n</div>\n原标题：《装配电工》";

    private static final String MARKER = "--- 职位描述正文（平台返回）---";

    @Test
    @DisplayName("T166-1 div → 换行、标签全剥掉、正文一个字不少")
    void divTagsBecomeNewlinesAndTextSurvives() {
        String cleaned = JobIngestServiceImpl.htmlToPlainText(REAL_DIV_SAMPLE);

        assertFalse(cleaned.contains("<div>"), "洗后不许再有 <div>");
        assertFalse(cleaned.contains("</div>"));
        assertTrue(cleaned.contains("试用期3000+提成 次月4500-10000"));
        assertTrue(cleaned.contains("8：30-20：00"));
        // 5 段正文各占一行（不是糊成一整行）
        String[] lines = cleaned.split("\n");
        assertTrue(lines.length >= 5, "5 个 div 段落应该变成至少 5 行，实际：" + lines.length);
        assertEquals("试用期3000+提成 次月4500-10000", lines[1].trim());
    }

    @Test
    @DisplayName("T166-2 标签独占一行的形态：不留空壳、不吃掉相邻正文")
    void multilineTagsDoNotSwallowNeighbourText() {
        String cleaned = JobIngestServiceImpl.htmlToPlainText(REAL_MULTILINE_SAMPLE);

        assertFalse(cleaned.contains("<"), "不该再有标签字符：" + cleaned);
        assertTrue(cleaned.startsWith("岗位要求："), "首行正文不能被吃掉：" + cleaned);
        assertTrue(cleaned.contains("职位福利：五险一金、加班补助、带薪年假"));
        assertTrue(cleaned.endsWith("原标题：《装配电工》"), "标签后面的正文要留下：" + cleaned);
        assertFalse(cleaned.contains("\n\n\n"), "连续空行折叠到 ≤2 个换行");
    }

    @Test
    @DisplayName("T166-3 ol/li 列表：条目边界保留（否则条目会粘成一坨）")
    void listItemsKeepTheirOwnLines() {
        String html = "岗位职责：<ol><li>负责质检标准执行</li><li>负责检验数据记录</li>"
                + "<li>参与供应商评审</li></ol>";

        String cleaned = JobIngestServiceImpl.htmlToPlainText(html);

        assertFalse(cleaned.contains("<ol>") || cleaned.contains("<li>"));
        assertTrue(cleaned.contains("负责质检标准执行\n负责检验数据记录\n参与供应商评审"),
                "三条职责必须各自成行，实际：" + cleaned.replace("\n", "\\n"));
    }

    @Test
    @DisplayName("T166-4 常见实体反转义（&nbsp; &amp; &lt; 数字实体）")
    void commonEntitiesAreDecoded() {
        String html = "岗位职责：&nbsp;负责&nbsp;Java&amp;Go 后端开发"
                + "&lt;团队 20 人&gt;，&#160;熟悉 Spring，&#x27;良好&#x27;沟通";

        String cleaned = JobIngestServiceImpl.htmlToPlainText(html);

        assertFalse(cleaned.contains("&nbsp;"));
        assertFalse(cleaned.contains("&amp;"));
        assertTrue(cleaned.contains("Java&Go 后端开发"), cleaned);
        assertTrue(cleaned.contains("<团队 20 人>"), "&lt;/&gt; 是正文里的书名号式尖括号，要还原：" + cleaned);
        assertTrue(cleaned.contains("'良好'沟通"), "数字实体 &#x27; 要还原成单引号：" + cleaned);
    }

    @Test
    @DisplayName("T166-5 幂等：f(f(x)) == f(x)（回填跑第二次 updated=0 的前提）")
    void cleaningIsIdempotent() {
        for (String sample : List.of(REAL_DIV_SAMPLE, REAL_MULTILINE_SAMPLE,
                "&amp;nbsp;双重转义 &amp;lt;div&amp;gt; 也要收敛",
                "岗位职责：<p>第一段</p><p>第二段</p>")) {
            String once = JobIngestServiceImpl.htmlToPlainText(sample);
            String twice = JobIngestServiceImpl.htmlToPlainText(once);
            assertEquals(once, twice, "洗两遍必须与洗一遍逐字相同：" + sample);
        }
    }

    @Test
    @DisplayName("T166-6 不吃正文：非空白字符逐字保留，且长度接近正文本身")
    void cleaningDoesNotEatTheBody() {
        for (String sample : List.of(REAL_DIV_SAMPLE, REAL_MULTILINE_SAMPLE)) {
            String cleaned = JobIngestServiceImpl.htmlToPlainText(sample);
            // 原样去掉标签后，把两边所有空白都压掉再比 —— 空白是可折叠的排版噪声，
            // 非空白字符（也就是正文本身）一个都不能少，也不能多。
            String withoutTags = sample.replaceAll("<[^>]*>", "");
            assertEquals(squeeze(withoutTags), squeeze(cleaned),
                    "洗后正文与「只删标签」的基准必须逐字一致：" + cleaned.replace("\n", "\\n"));

            // 长度口径：洗后长度至少是"正文非空白字符数"的 0.85（换行/空格只占少数），
            // 低于它说明正文被吃了，而不是标签被删了。
            int bodyChars = squeeze(withoutTags).length();
            assertTrue(cleaned.length() >= bodyChars * 0.85,
                    "洗后 " + cleaned.length() + " 字，正文本身 " + bodyChars + " 字，缩水过多");
        }
    }

    /** 压掉全部空白（含 &nbsp; 解出来的全角空格），用于"正文有没有被吃掉"的对比。 */
    private static String squeeze(String text) {
        return text.replaceAll("[\\s\\u00a0\\u3000]+", "");
    }

    @Test
    @DisplayName("T166-7 不误伤正文里的半角尖括号（1<2、年龄<35、模板 <T>）")
    void nonTagAngleBracketsAreKept() {
        String text = "任职要求：年龄<35，能接受 1<2 的排班逻辑，熟悉 C++ 模板 <T>";

        String cleaned = JobIngestServiceImpl.htmlToPlainText(text);

        assertTrue(cleaned.contains("年龄<35"), cleaned);
        assertTrue(cleaned.contains("1<2"), cleaned);
        assertTrue(cleaned.contains("<T>"), "泛型写法 <T> 不是 HTML 标签，不能被剥掉：" + cleaned);
    }

    @Test
    @DisplayName("T166-8 清洗接在提取链上：写库文本已无标签，且来源仍是 raw_fallback")
    void backfillWritesCleanedTextIntoJdColumn() {
        String raw = "{\"jobId\":\"CC9\",\"x\":1}\n\n" + MARKER + "\n" + "岗位职责：" + REAL_DIV_SAMPLE;
        given(jobMapper.selectJdBackfillBySource("zhilian", true, 80, 10))
                .willReturn(List.of(zhilian(919L)));
        given(jobMapper.selectRawTextById(919L)).willReturn(raw);
        given(jobMapper.backfillJdFromRawById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request("zhilian", 10));

        assertEquals(1, response.getUpdated());
        assertEquals(0, response.getDetailCalls(), "T166 不许因为洗正文去发详情请求");
        ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        verify(jobMapper).backfillJdFromRawById(eq(919L), written.capture(), eq("raw_fallback"), eq(80));
        assertFalse(written.getValue().contains("<div>"), "写进 jd_text 的必须是洗过的正文");
        assertFalse(written.getValue().contains(MARKER));
        assertTrue(written.getValue().contains("试用期3000+提成"), "正文不能丢");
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

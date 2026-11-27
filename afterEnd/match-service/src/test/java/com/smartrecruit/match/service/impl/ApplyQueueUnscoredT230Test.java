package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.dto.ApplyQueueStats;
import com.smartrecruit.match.dto.ApplyQueueView;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.idempotency.ConfirmTokenService;
import com.smartrecruit.match.mapper.ApplyActionLogMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.ApplyQueueScorer;
import com.smartrecruit.match.service.ApplicationService;
import com.smartrecruit.match.service.GreetingDraftService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * T230：未评分不要画成 0 分。
 *
 * <p>用户的原话是「都没有，怎么来的 65 分」—— 手工登记的行没走打分器，页面却把
 * {@code score=0} 当成"系统算出它很差"渲染成四条 0 进度条。这里钉三件事：
 * <ol>
 *   <li>判据本身（{@link ApplyQueueScorer#isScored}）；</li>
 *   <li>SQL 排序里那个表达式与 Java 判据<b>两头对钉</b>（否则"沉底"和"显示未评分"会说的不是同一批行）；</li>
 *   <li>列表过滤 / 角标计数 / view 上的 {@code scored} 标记。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class ApplyQueueUnscoredT230Test {

    private static final Long USER_ID = 5L;
    private static final String TEST_SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String POSTING = "https://www.zhipin.com/job_detail/abc.html";

    @Mock private ApplyQueueMapper queueMapper;
    @Mock private ApplyActionLogMapper actionLogMapper;
    @Mock private ScoringDataMapper scoringDataMapper;
    @Mock private GreetingDraftService greetingDraftService;
    @Mock private CollectorApplyClient collector;
    @Mock private ApplicationService applicationService;

    private ApplyQueueServiceImpl service;

    private void initTable() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), ApplyQueue.class);
    }

    private ApplyQueueServiceImpl service() {
        return new ApplyQueueServiceImpl(queueMapper, actionLogMapper, scoringDataMapper,
                greetingDraftService, collector, new ConfirmTokenService(TEST_SECRET), applicationService);
    }

    private static ApplyQueue row(long id, String reason, String hit, String miss) {
        ApplyQueue row = new ApplyQueue();
        row.setId(id);
        row.setUserId(USER_ID);
        row.setJobUrl(POSTING);
        row.setTitle("Java 开发");
        row.setStatus("PENDING");
        row.setScore(0);
        row.setReason(reason);
        row.setHitSkills(hit);
        row.setMissSkills(miss);
        return row;
    }

    // ==================== ① 判据 ====================

    @Test
    @DisplayName("手工登记的 id=20/21：reason 不以「技能=」开头 → 未评分")
    void manualRowsAreUnscored() {
        String reason = "手工登记（T227 真实发送验收）：该岗位无技能数据，未参与评分";
        assertThat(ApplyQueueScorer.isScored(reason, List.of(), List.of())).isFalse();
        assertThat(ApplyQueueScorer.isScored(reason, null, null)).isFalse();
    }

    @Test
    @DisplayName("搜索到但无技能的 id=8：有「技能=」前缀但 hit/miss 都空 → 未评分")
    void neutralSkillRowIsUnscored() {
        String reason = "技能=20/40;薪资=10/20;城市=0/20;标题=20/20|技能未命中；薪资缺少可比信息";
        assertThat(ApplyQueueScorer.isScored(reason, List.of(), List.of())).isFalse();
        assertThat(ApplyQueueScorer.isScored(reason, null, List.of())).isFalse();
    }

    @Test
    @DisplayName("正常打分行：前缀 + 至少一边有技能 → 已评分（全命中只有 hit、全缺失只有 miss 都算）")
    void scoredRowsAreScored() {
        String reason = "技能=32/40;薪资=20/20;城市=20/20;标题=10/20|命中 Java";
        assertThat(ApplyQueueScorer.isScored(reason, List.of("Java"), List.of())).isTrue();
        assertThat(ApplyQueueScorer.isScored(reason, null, List.of("Spring"))).isTrue();
    }

    @Test
    @DisplayName("INBOUND 未评分文案自己就得被判成未评分（不然落库即自相矛盾）")
    void unscoredReasonConstantIsUnscored() {
        assertThat(ApplyQueueScorer.UNSCORED_REASON).doesNotStartWith("技能=");
        assertThat(ApplyQueueScorer.isScored(ApplyQueueScorer.UNSCORED_REASON, null, null)).isFalse();
    }

    // ==================== ② SQL 表达式 ↔ Java 判据 两头对钉 ====================

    @Test
    @DisplayName("排序表达式与 isScored 同口径：同一批输入两边结论必须一致")
    void orderByExpressionAgreesWithJavaPredicate() {
        String orderBy = ApplyQueueServiceImpl.ORDER_BY_SCORED_FIRST;
        assertThat(orderBy).contains("reason LIKE '技能=%'")
                // 技能串要先去掉分隔符再判空：只剩 ",," 的串在 Java 侧 split 出来是空列表
                .contains("REPLACE(COALESCE(hit_skills,''), ',', '') <> ''")
                .contains("REPLACE(COALESCE(miss_skills,''), ',', '') <> ''")
                // 已评分 DESC = true(1) 在前、false(0) 在后
                .startsWith("ORDER BY (reason LIKE '技能=%' AND (REPLACE(COALESCE(hit_skills,''), ',', '') <> '' "
                        + "OR REPLACE(COALESCE(miss_skills,''), ',', '') <> '')) DESC,")
                .endsWith("score DESC,created_at DESC,id DESC");

        // 用 Java 把那个 SQL 布尔表达式逐字翻译一遍，对同一组输入比对
        List<String[]> cases = new ArrayList<>();
        cases.add(new String[]{"手工登记：无技能数据", null, null});
        cases.add(new String[]{"技能=20/40;薪资=10/20|技能未命中", null, null});
        cases.add(new String[]{"技能=20/40;薪资=10/20|技能未命中", "", ""});
        cases.add(new String[]{"技能=32/40;薪资=20/20|命中 Java", "Java,MySQL", null});
        cases.add(new String[]{"技能=13/40;薪资=10/20|技能未命中", null, "C++,C"});
        cases.add(new String[]{null, "Java", null});
        cases.add(new String[]{" 技能=20/40", "Java", null}); // 前面有空格：Java 的 startsWith 判 false，LIKE '技能=%' 也判 false
        for (String[] c : cases) {
            boolean sql = likePrefix(c[0]) && (nonEmpty(c[1]) || nonEmpty(c[2]));
            boolean java = ApplyQueueScorer.isScored(c[0], split(c[1]), split(c[2]));
            assertThat(java).as("reason=[%s] hit=[%s] miss=[%s]", c[0], c[1], c[2]).isEqualTo(sql);
        }
    }

    private static boolean likePrefix(String reason) {
        return reason != null && reason.startsWith("技能=");
    }

    private static boolean nonEmpty(String value) {
        return value != null && !value.isEmpty();
    }

    /**
     * 与生产链路同口径：库里的逗号串先经 {@code splitSkills}（空白 → 空列表）再进 {@code isScored}。
     * 测试若把 {@code ""} 直接包成 {@code List.of("")}，就会凭空造出一个生产里不存在的"非空列表"。
     */
    private static List<String> split(String joined) {
        return joined == null || joined.isBlank() ? Collections.emptyList() : List.of(joined.split(","));
    }

    // ==================== ③ 列表 / 统计 / view ====================

    @Test
    @DisplayName("list 带 source=INBOUND（大小写不敏感）→ SQL 里有 source 过滤，且未评分沉底排序仍在")
    void listFiltersBySourceCaseInsensitively() {
        initTable();
        when(queueMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<ApplyQueue> query = invocation.getArgument(1);
            assertThat(query.getSqlSegment()).contains("source = ").endsWith(ApplyQueueServiceImpl.ORDER_BY_SCORED_FIRST);
            assertThat(query.getParamNameValuePairs().values()).contains("INBOUND");
            Page<ApplyQueue> page = invocation.getArgument(0);
            page.setTotal(0);
            return page;
        });

        service().list(USER_ID, null, null, " inbound ", 1, 20);
    }

    @Test
    @DisplayName("list 不带 source → 不过滤（两个分组之外的老调用方行为不变）")
    void listWithoutSourceDoesNotFilter() {
        initTable();
        when(queueMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<ApplyQueue> query = invocation.getArgument(1);
            assertThat(query.getSqlSegment()).doesNotContain("source =").endsWith(ApplyQueueServiceImpl.ORDER_BY_SCORED_FIRST);
            Page<ApplyQueue> page = invocation.getArgument(0);
            page.setTotal(0);
            return page;
        });

        service().list(USER_ID, null, null, null, 1, 20);
    }

    @Test
    @DisplayName("view.scored：三条真实样本（id=8 / 20 / 正常行）各自的标记")
    void viewCarriesScoredFlag() {
        initTable();
        ApplyQueue neutral = row(8, "技能=20/40;薪资=10/20;城市=0/20;标题=20/20|技能未命中", null, null);
        ApplyQueue manual = row(20, "手工登记（T227 真实发送验收）：该岗位无技能数据，未参与评分", null, null);
        ApplyQueue scored = row(1, "技能=30/40;薪资=10/20;城市=0/20;标题=20/20|命中 Java", "Java,MySQL", "SpringCloud");
        when(queueMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<ApplyQueue> page = invocation.getArgument(0);
            page.setTotal(3);
            page.setRecords(List.of(neutral, manual, scored));
            return page;
        });

        List<ApplyQueueView> views = service().list(USER_ID, null, null, null, 1, 20).getRecords();

        assertThat(views).extracting(ApplyQueueView::getId).containsExactly(8L, 20L, 1L);
        assertThat(views).extracting(ApplyQueueView::isScored).containsExactly(false, false, true);
        assertThat(views).extracting(ApplyQueueView::getSource).containsOnly("SEARCH"); // 老行没有 source 时按 SEARCH 回
    }

    @Test
    @DisplayName("stats：按来源计数进角标，状态卡不受影响")
    void statsCountsBySource() {
        when(queueMapper.countByStatus(USER_ID)).thenReturn(List.of(Map.of("status", "PENDING", "cnt", 10L)));
        when(queueMapper.countBySource(USER_ID)).thenReturn(List.of(
                Map.of("source", "SEARCH", "cnt", 10L), Map.of("source", "INBOUND", "cnt", 3L)));

        ApplyQueueStats stats = service().stats(USER_ID);

        assertThat(stats.getPending()).isEqualTo(10);
        assertThat(stats.getSearchCount()).isEqualTo(10);
        assertThat(stats.getInboundCount()).isEqualTo(3);
    }
}

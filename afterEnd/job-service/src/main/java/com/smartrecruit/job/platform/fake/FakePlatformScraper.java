package com.smartrecruit.job.platform.fake;

import com.smartrecruit.job.platform.DetailCapability;
import com.smartrecruit.job.platform.DetailCommand;
import com.smartrecruit.job.platform.PlatformJobItem;
import com.smartrecruit.job.platform.PlatformScraper;
import com.smartrecruit.job.platform.Platforms;
import com.smartrecruit.job.platform.SearchCommand;
import com.smartrecruit.job.platform.SearchResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * T151 验收②：<b>「不碰任何既有文件也能接入一个平台」的活证据</b>。
 *
 * <h3>它证明的是什么</h3>
 * 工单要求"写一个 FakePlatformScraper（platform=fake），不碰任何既有文件，启动后
 * {@code /api/job/list?source=fake} 能过滤到它入库的数据 —— 证明注册表真的生效"。
 *
 * <p>本文件是 T151 里<b>唯一</b>为"fake 平台"新增的东西：没有改
 * {@code JobIngestServiceImpl}、没有改 {@code PlatformScraperRegistry}、
 * 没有改 {@code IngestRequest}、没有改数据库、没有改前端。
 * 加平台的代价 = 这个类 + 类上的 {@code @Component}。
 *
 * <h3>为什么数据是"凭空造的"还能入库</h3>
 * 它会返回 3 条字段齐全的假岗位，走的是<b>和真实平台完全一样</b>的入库链路
 * （IngestGuard 校验 → 判重 → 落 job 表 → 刷新缓存）。所以只要
 * {@code /api/job/list?source=fake} 能查到这 3 条，就说明"新平台 → 注册表 → 编排 →
 * 入库 → 列表"整条链路都通了，而不是只证明"Spring 装配没报错"。
 *
 * <h3>为什么 URL 用 zhipin.com 而不是 fake.local</h3>
 * 因为 {@code IngestGuard} 有一道 host 白名单（zhipin/liepin/zhaopin，T148 的安全收口），
 * 而<b>我不打算为了一个验收去放宽线上安全配置</b>（那才是真的危险）。
 * 这些 URL 只是字符串：本类<b>从不出网</b>，一个 HTTP 请求都不发。
 * 代价是库里的 {@code source_url} 看起来像 BOSS 的链接 —— 所以 {@code source} 写死
 * {@code fake}，用来源字段区分，验收完立即清理（见报告 §Fake 平台证明）。
 *
 * <h3>为什么挂 {@code @Profile}</h3>
 * "加平台只要一个类"不等于"假平台应该常驻生产"。用 profile 把它关在门外：
 * 不加 {@code --spring.profiles.active=t151-fake} 时它<b>不会被实例化</b>，
 * 注册表里也不会有 {@code fake}。这样既证明了扩展点的能力，又没给生产留一个
 * 能往库里灌假数据的后门。
 */
@Slf4j
@Component
@Profile("t151-fake")
public class FakePlatformScraper implements PlatformScraper {

    /** 假平台 key。故意不叫 boss/liepin/zhilian，避免与真实平台混淆。 */
    public static final String PLATFORM = "fake";

    /** 本平台"搜到"的条数。3 条够看出入库与过滤，又不至于污染太多行。 */
    private static final int FAKE_ITEM_COUNT = 3;

    @Override
    public String platform() {
        return PLATFORM;
    }

    /**
     * 返回固定的 3 条假岗位。
     *
     * <p>不看 {@link SearchCommand} 的任何字段：假平台的目的是验证"链路通不通"，
     * 不是验证"搜索参数对不对"（那是真实适配器与采集端的事）。
     * 但仍然<b>如实返回分页元信息</b>（1 页、没有更多），否则它就成了接口契约的反例。
     */
    @Override
    public SearchResult search(SearchCommand cmd) {
        log.info("[T151-fake] 收到搜索请求 query={} city={}，返回 {} 条固定假数据（不出网）",
                cmd == null ? null : cmd.getQuery(),
                cmd == null ? null : cmd.getCity(), FAKE_ITEM_COUNT);

        List<PlatformJobItem> items = new ArrayList<>(FAKE_ITEM_COUNT);
        for (int i = 1; i <= FAKE_ITEM_COUNT; i++) {
            items.add(fakeItem(i));
        }
        return new SearchResult(PLATFORM, items, 1, false, SearchResult.StopReason.SHORT_PAGE);
    }

    /**
     * 假平台没有详情端点 —— {@code Optional.empty()} 就是"没有实现"的正式表达
     * （见 {@link PlatformScraper#detail(DetailCommand)} 的契约），不是失败。
     */
    @Override
    public Optional<PlatformJobItem> detail(DetailCommand cmd) {
        return Optional.empty();
    }

    /** 与智联同构：检索结果自带全部字段，不需要第二步。 */
    @Override
    public DetailCapability detailCapability() {
        return DetailCapability.NONE;
    }

    @Override
    public Optional<String> detailKey(DetailCommand cmd) {
        return Optional.empty();
    }

    /** 不出网 ⇒ 不需要限流间隔。 */
    @Override
    public void pauseBeforeDetail(String reason) {
        log.info("[T151-fake] 假平台不做请求，跳过间隔（{}）", reason);
    }

    private static PlatformJobItem fakeItem(int seq) {
        PlatformJobItem item = new PlatformJobItem();
        // 判重键：source_job_id + source，唯一，重复跑会走"重复"分支而不是再插一条。
        item.setSourceJobId("t151-fake-" + seq);
        item.setSourceUrl("https://www.zhipin.com/job_detail/t151-fake-" + seq + ".html");
        item.setTitle("T151假平台验证岗位-" + seq);
        item.setCompanyName("T151验证公司");
        item.setCity("长沙");
        item.setDistrict("岳麓区");
        item.setSalaryRaw("10-" + (12 + seq) + "K");
        item.setExperience("1-3年");
        item.setEducation("本科");
        item.setIndustry("互联网");
        item.setCompanyScale("100-499人");
        item.setCompanyStage("B轮");
        item.setWelfare(List.of("五险一金", "双休"));
        item.setSkills(List.of("Java", "Spring Boot"));
        // 正文要 ≥ 80 字符才算"有 JD"（JD_MIN_LENGTH），这里给足，便于核对落库效果。
        item.setJdText("岗位职责：" + seq + "、负责平台适配器接入的验证工作；"
                + "2、核对入库字段是否与真实平台一致；3、配合清理验收数据。"
                + "任职要求：熟悉 Java 与 Spring，能读懂注册表装配逻辑，具备基本的排障能力。");
        item.setRawText("{\"source\":\"fake\",\"note\":\"T151 验收用假数据，不出网\"}");
        item.setSource(PLATFORM);
        return item;
    }
}

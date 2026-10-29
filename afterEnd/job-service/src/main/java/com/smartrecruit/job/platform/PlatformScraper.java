package com.smartrecruit.job.platform;

import java.util.Optional;

/**
 * 平台适配器（T151，对标 JobSpy 的 {@code Scraper(ABC)}）。
 *
 * <h3>它把什么东西收进来了</h3>
 * 改造前"加一个平台"要动的地方散在五处（详见报告 §散落点）：
 * {@code BossApiClient} 的常量与 detail 分支、{@code JobIngestServiceImpl} 的
 * 直取/详情编排、{@code DetailPacer} 的间隔档、admin-service 的白名单与分页表、
 * 前端下拉。本接口收掉的是前三个 —— 它们决定"数据怎么进来"，也最容易改错。
 *
 * <h3>失败语义（沿用 T148，两级，不许合成一个）</h3>
 * <ul>
 *   <li><b>整站失败</b>：{@link #search(SearchCommand)} 直接抛出（采集端不可达、
 *       风控 409、限流 429…）。调用方必须<b>停止整批</b>，不要重试。</li>
 *   <li><b>单条跳过</b>：{@link #detail(DetailCommand)} 抛出的异常只影响这一条。</li>
 * </ul>
 * 实现方<b>照实抛原始异常</b>即可，分类交给 {@link PlatformFailures#classify(Throwable)} ——
 * 因为 T123 的"标记下架"依赖 {@code CollectorDetailException} 上的结构化证据，
 * 在适配层把异常换一种类型会把这些证据弄丢（理由写在 PlatformFailures 类注释里）。
 *
 * <h3>实现一个平台要做什么（Fake 平台就是照这个清单写的）</h3>
 * <ol>
 *   <li>写一个实现类，{@code @Component}；</li>
 *   <li>{@link #platform()} 返回它的规范 key（见 {@link Platforms}）；</li>
 *   <li>{@link #search(SearchCommand)} 返回列表 + 分页元信息；</li>
 *   <li>{@link #detailCapability()} 说明能不能取详情、怎么取；取不了就
 *       {@link #detail(DetailCommand)} 返回 {@link Optional#empty()}。</li>
 * </ol>
 * <b>不需要改任何既有文件</b> —— 注册表是构造注入 {@code List<PlatformScraper>} 建的。
 */
public interface PlatformScraper {

    /**
     * 平台规范 key（{@code boss} / {@code liepin} / {@code zhilian} / 以后新增的）。
     *
     * <p>必须与 {@link Platforms#normalize(String)} 的返回值一致，
     * 否则注册表里会有两个 key 指向同一个平台的一个实例，而查表永远查不到。
     */
    String platform();

    /**
     * 按条件搜一轮。
     *
     * <p>整站级失败<b>直接抛</b>（不返回空列表）：返回空列表的语义是"这个条件没有岗位"，
     * 与"平台挂了"混在一起的话，上层会把封号当成"今天没数据"。
     */
    SearchResult search(SearchCommand cmd);

    /**
     * 取一条岗位的详情。
     *
     * <p>{@link Optional#empty()} 的语义是"这个平台取不了详情"（例如智联的检索响应
     * 自带正文），<b>不是</b>"这条取失败了"。后者要抛异常 —— 两者在上层的处置完全不同
     * （前者走"用列表里的正文"，后者记 {@code failed}/{@code notFound}）。
     *
     * <p><b>为什么返回 {@code Optional<PlatformJobItem>} 而不是工单里写的
     * {@code Optional<String>}</b>：JD 正文落库时还有一列 {@code job.jd_source}，
     * 取值是 {@code detail} 或 {@code raw_fallback}（取决于正文是从
     * {@code description} 还是 {@code raw_text.jd} 里取到的，见
     * {@code JobIngestServiceImpl#resolveJdText}）。只返回一个 String 会把这个区别
     * 抹平 —— 结果是<b>静默数据退化</b>：{@code raw_fallback} 那批会被写成
     * {@code detail}，不报错、没人发现。若要"只要正文"的便捷形态，用
     * {@link #detailText(DetailCommand)}，它由本方法派生，不会漂。
     */
    Optional<PlatformJobItem> detail(DetailCommand cmd);

    /** 「只要正文」的便捷形态：由 {@link #detail(DetailCommand)} 派生，空 → 空。 */
    default Optional<String> detailText(DetailCommand cmd) {
        return detail(cmd).map(PlatformJobItem::getJdText);
    }

    /**
     * 这条要用什么引用键去取详情；<b>空 = 这条根本取不了，别发请求</b>。
     *
     * <h3>为什么"能不能取"要能和"取失败了"分开</h3>
     * 猎聘的直取路径上有一类目标：库里 {@code source_job_id} 为空、URL 形态也抽不出 id。
     * 对这种目标，改造前的实现是<b>一个请求都不发</b>、记 {@code notFound}
     * 并注明"未消耗任何详情额度"。如果等到 {@link #detail(DetailCommand)} 抛异常
     * 才知道，那已经多等了一次间隔（3~5s）、还把 {@code detailCalls} 记成了 1 ——
     * 三个可观测数字同时失真，而且是静默的。
     *
     * <p>所以调用方在发请求<b>之前</b>先问这一句。它同时也是各平台"引用键从哪来"的
     * 唯一声明：BOSS 用 {@code security_id}（只能从搜索结果拿）、
     * 猎聘用 {@code source_job_id} + 真实 URL、智联没有。
     */
    Optional<String> detailKey(DetailCommand cmd);

    /** 这个平台能不能取详情、按什么键取。编排层据此选路径，<b>不看平台名</b>。 */
    DetailCapability detailCapability();

    /**
     * 这个平台支持"按 id 逐条取详情"吗（采集端能力探测）。
     *
     * <p>只有 BOSS 有这条分叉：它的采集端可能没升级（没有 {@code /api/jobs/detail}），
     * 那就退回"按前缀批量取"的旧路径。默认 {@code false} = 不需要探测。
     */
    default boolean supportsPerIdDetail() {
        return false;
    }

    /**
     * 两条详情请求之间的强制间隔（<b>各平台自己的档位</b>）。
     *
     * <p>为什么放在接口里而不是留在 {@code DetailPacer} 的两个写死方法里：
     * BOSS 是 15~25s（详情接口记风控账），猎聘是 3~5s（静态 HTML）。第三个平台
     * 该等多久是<b>这个平台自己的知识</b>，不是编排层的。放进接口后，
     * 加平台不用去改 {@code DetailPacer}，也不会有人顺手把 BOSS 的 15s 下限带下去。
     *
     * @param reason 写进日志的"为谁等"，例如 {@code detail:job=34}
     */
    void pauseBeforeDetail(String reason);
}

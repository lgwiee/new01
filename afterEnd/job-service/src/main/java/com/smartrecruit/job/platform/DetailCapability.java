package com.smartrecruit.job.platform;

/**
 * 一个平台"能不能取详情、怎么取"（T151）。
 *
 * <h3>为什么用能力枚举，而不是让编排层问 {@code plaftform.equals("liepin")}</h3>
 * 改造前 {@code JobIngestServiceImpl} 里有三段这样的判断：
 * {@code isDirectDetailPlatform(target)}、{@code applyForQuery} 开头的
 * {@code !PLATFORM_BOSS.equalsIgnoreCase(...)}、以及 {@code DetailPacer} 里
 * "BOSS 走 15~25s、猎聘走 3~5s"的两档实现。三处判断的<b>依据其实是同一件事</b>：
 * 这个平台的详情是"按 id 点开"、"按加密引用换"，还是"根本没有"。
 *
 * <p>把它写成枚举之后，编排层只需要 {@code switch (capability)}，
 * 加平台不用回来改判断；平台名字符串<b>不再出现在编排代码里</b>。
 *
 * <h3>为什么 BY_SECURITY_ID 与 BY_PLATFORM_ID 要分开</h3>
 * 二者的<b>额度成本完全不同</b>：BOSS 的 {@code security_id} 只能从搜索结果里拿，
 * 所以想要详情<b>必须先搜一轮</b>（一次搜索 = 一次翻页额度）；猎聘的 id 库里就有，
 * 点开详情<b>一条搜索都不发</b>。合成一个枚举值的话，编排层就没法只给后者
 * 走"不搜索"的快路径 —— T120 专门为此拆过一次，这里不能再合回去。
 */
public enum DetailCapability {

    /** 没有详情端点（智联：检索响应自带正文）。detail() 恒返回 empty。 */
    NONE,

    /**
     * 按 {@code security_id} 取详情（BOSS）。
     *
     * <p>引用键只能从搜索结果里拿到 ⇒ 必须先搜索定位，再逐条打详情。
     */
    BY_SECURITY_ID,

    /**
     * 按平台岗位 ID 直接取详情（猎聘）。
     *
     * <p>ID 在 {@code job.source_job_id} 里 ⇒ 不搜索、直接点开。T120 的
     * {@code direct_platform_id} 模式就是这条路。
     */
    BY_PLATFORM_ID
}

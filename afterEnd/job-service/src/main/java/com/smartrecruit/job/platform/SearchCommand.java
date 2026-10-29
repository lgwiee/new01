package com.smartrecruit.job.platform;

import com.smartrecruit.job.dto.IngestRequest;
import lombok.Data;

/**
 * 「去这个平台搜一轮」的入参（T151）。
 *
 * <h3>为什么不让 scraper 直接收 {@link IngestRequest}</h3>
 * {@code IngestRequest} 是<b>对外 HTTP 契约</b>：它包含 {@code rawText}（导入模式）、
 * {@code source}（来源覆盖）这些"跟平台没关系"的字段。scraper 只该知道"搜什么"，
 * 不该知道"调用方是粘贴导入还是采集"。两层混在一起，将来给 scraper 加个平台专属参数
 * 就会污染对外接口。
 *
 * <h3>为什么不直接复用 {@code IngestRequest} 但忽略多余字段</h3>
 * 那样"这个平台到底用到了哪些参数"就只存在于实现里，读接口签名看不出来。
 * 现在 {@code SearchCommand} 的字段列表就是答案。
 *
 * <p><b>⚠️ 与 {@link IngestRequest} 的字段必须一一对应</b>：漏一个就是静默的行为差异
 * （最典型的是 {@code withDetail} —— 漏掉它会让"带 JD 采集"静默失效，且不报错）。
 * {@code SearchCommandTest#与 IngestRequest 互转不丢字段} 就是为这条约束写的。
 */
@Data
public class SearchCommand {

    private String query;
    private String city;
    private String salary;
    private String experience;
    private String education;

    /** 连续抓取页数上限（每页条数由平台决定，见采集端）。 */
    private Integer pages;
    /** 最多入库条数，在已抓取结果上截断。 */
    private Integer count;

    /** 翻页间隔（秒），透传给采集端。 */
    private Double delayMin;
    private Double delayMax;

    /** 是否让采集端逐条取详情补 JD（只有 BOSS 支持，见 {@link IngestRequest#getWithDetail()}）。 */
    private Boolean withDetail;
    private Double detailDelayMin;
    private Double detailDelayMax;

    /** 目标平台（规范 key，见 {@link Platforms#normalize(String)}）。 */
    private String platform;

    /** 入库来源标识（与 platform 分开，导入模式下二者可以不同）。 */
    private String source;

    /** 从对外请求构造。 */
    public static SearchCommand from(IngestRequest request) {
        SearchCommand cmd = new SearchCommand();
        if (request == null) {
            cmd.setPlatform(Platforms.DEFAULT);
            return cmd;
        }
        cmd.setQuery(request.getQuery());
        cmd.setCity(request.getCity());
        cmd.setSalary(request.getSalary());
        cmd.setExperience(request.getExperience());
        cmd.setEducation(request.getEducation());
        cmd.setPages(request.getPages());
        cmd.setCount(request.getCount());
        cmd.setDelayMin(request.getDelayMin());
        cmd.setDelayMax(request.getDelayMax());
        cmd.setWithDetail(request.getWithDetail());
        cmd.setDetailDelayMin(request.getDetailDelayMin());
        cmd.setDetailDelayMax(request.getDetailDelayMax());
        cmd.setPlatform(request.getPlatform());
        cmd.setSource(request.getSource());
        return cmd;
    }

    /**
     * 回到采集端调用所需的 {@link IngestRequest}。
     *
     * <p><b>为什么不复用同一个对象：</b>采集端客户端的入参就是 {@code IngestRequest}
     * （它的字段与 FastAPI 的参数一一对齐，且中文编码的坑写在那个类里）。
     * 在这里新建一个，等于把"HTTP 契约"这层挡在 scraper 内部；
     * 一旦哪天采集端换了契约，改动只落在 {@code AbstractCollectorScraper}。
     */
    public IngestRequest toIngestRequest() {
        IngestRequest request = new IngestRequest();
        request.setQuery(query);
        request.setCity(city);
        request.setSalary(salary);
        request.setExperience(experience);
        request.setEducation(education);
        request.setPages(pages);
        request.setCount(count);
        request.setDelayMin(delayMin);
        request.setDelayMax(delayMax);
        request.setWithDetail(withDetail);
        request.setDetailDelayMin(detailDelayMin);
        request.setDetailDelayMax(detailDelayMax);
        request.setPlatform(platform);
        request.setSource(source);
        return request;
    }
}

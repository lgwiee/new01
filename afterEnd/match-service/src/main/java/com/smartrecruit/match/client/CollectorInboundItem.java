package com.smartrecruit.match.client;

import lombok.Data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * T230：采集端「谁来找我」里的一条会话（只取落 {@code apply_queue} 与页面展示需要的字段）。
 *
 * <p>字段名照抄采集端 {@code boss_agent_cli.inbound.collect_inbound} 的输出；
 * 解析时对别名做了容忍（{@code name / companyName / jobTitle…}），采集端小幅改名不至于让同步整批失败。
 *
 * <p><b>采集端不给会话 id</b>：同一会话的幂等靠"岗位链接"或"对方 + 公司 + 岗位"合成键，见
 * {@code ApplyQueueServiceImpl#inboundKey}。
 */
@Data
public class CollectorInboundItem {

    /** 对方姓名，如「滕女士」。 */
    private String peerName;

    /** 对方公司（采集端从列表文本里切出来的，可能带城市前缀）。 */
    private String company;

    /** 对方职位，如「人事主管」。 */
    private String role;

    /** 对方最后一句。 */
    private String lastMessage;

    /** 会话列表上的时间标签（08:47 / 昨天 / 11月24日），只是展示用，不参与排序。 */
    private String at;

    /** 会话里挂的岗位名；对方没带岗位时为空。 */
    private String jobTitle;

    private String salary;

    private String city;

    /** 「查看职位」抓到的真实岗位链接；没抓到时为空串。 */
    private String jobUrl;

    /** 采集端目前不给技能；留这个字段是为了它将来给的时候不必再改解析。 */
    private List<String> skills = Collections.emptyList();

    /**
     * 采集端单条读取失败时的原因（{@code {"error": "...", "index": n}}）。
     *
     * <p><b>不在这里丢掉这种条目</b>：丢掉的话 service 就数不出"有几条没读到"，
     * 页面上"Skipped"永远是 0，用户会以为"就只有这么多人找我"。由 service 把它计入 skipped。
     */
    private String error;

    /** 对应采集端列表里的序号，只用于日志定位是第几条会话没读到。 */
    private Integer index;

    /** 解析采集端条目；{@code error} 条目保留并打上 {@link #error}，调用方按 skipped 处理。 */
    public static List<CollectorInboundItem> parse(List<?> raw) {
        List<CollectorInboundItem> items = new ArrayList<>();
        for (Object obj : raw) {
            if (!(obj instanceof Map<?, ?> m)) {
                continue;
            }
            CollectorInboundItem item = new CollectorInboundItem();
            if (m.get("error") != null) {
                item.setError(String.valueOf(m.get("error")).trim());
                Object index = m.get("index");
                item.setIndex(index instanceof Number n ? n.intValue() : null);
                items.add(item);
                continue;
            }
            item.setPeerName(firstText(m, "peerName", "name", "recruiterName"));
            item.setCompany(firstText(m, "company", "companyName"));
            item.setRole(firstText(m, "role", "jobTitleOfRecruiter"));
            item.setLastMessage(firstText(m, "lastMessage", "last_message", "message"));
            item.setAt(firstText(m, "at", "time"));
            item.setJobTitle(firstText(m, "jobTitle", "title", "positionName"));
            item.setSalary(firstText(m, "salary", "salaryDesc"));
            item.setCity(firstText(m, "city"));
            item.setJobUrl(firstText(m, "jobUrl", "job_url", "url"));
            Object skills = m.get("skills");
            if (skills instanceof List<?> list) {
                List<String> names = new ArrayList<>();
                for (Object o : list) {
                    if (o != null && !String.valueOf(o).isBlank()) {
                        names.add(String.valueOf(o).trim());
                    }
                }
                item.setSkills(names);
            }
            items.add(item);
        }
        return items;
    }

    private static String firstText(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }
}

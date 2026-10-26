package com.smartrecruit.job.service.impl;

import com.smartrecruit.job.dto.BossJobItem;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 一页搜索结果的位置索引（T113）。
 *
 * <h3>解决的具体问题</h3>
 * T112 的做法是<b>为每条岗位各搜一次</b>（标题一次、公司名一次），拿到结果后用
 * {@code indexOfSourceUrl} 线性扫一遍找目标。5 条岗位 = 6~10 次列表请求，
 * 而每次列表请求 BOSS 侧要 3~6s。
 *
 * <p>T113 改成"一页搜完、整页匹配"：一次 {@code query} 拿 15 条，
 * 把整页建成索引，待补列表里的每条都来查一次。
 *
 * <h3>为什么主键用 job_id 而不是整条 URL</h3>
 * 工单里的要求，理由也很硬：{@code source_url} 是最容易漂的字段 ——
 * 采集端可能挂跟踪参数（{@code ?ka=search_list_1}）、可能补尾斜杠、
 * 平台改版还可能换域名。而 {@code job_id} 是岗位的<b>主键</b>，
 * 只要岗位还在，它在哪个页面、带什么参数都不会变。
 * URL 比较留作兜底（极少数平台 URL 里没有 job_id）。
 *
 * <h3>大小写</h3>
 * 两个键都<b>转小写</b>再存。BOSS 的 job_id 是 base36 随机串，
 * 同一个岗位在不同接口里的字母大小写偶有出入（实测详情页 URL 与列表接口给的不完全一致），
 * 严格比较会漏匹配 —— 漏匹配的表现是"明明在页里却说没找到"，
 * 属于最难查的那类 bug（不报错，只是补不上）。
 */
final class JdLocateIndex {

    /** 路径标记：BOSS 详情页是 {@code /job_detail/<job_id>.html}。 */
    private static final String JOB_DETAIL_MARK = "/job_detail/";

    private final Map<String, Located> byJobId = new HashMap<>();
    private final Map<String, Located> byUrl = new HashMap<>();
    private final int size;

    private JdLocateIndex(int size) {
        this.size = size;
    }

    /** 一条命中的结果：它在<b>本页</b>的第几位 + 原始 item（里面带 security_id）。 */
    record Located(int position, BossJobItem item) {
    }

    static JdLocateIndex of(List<BossJobItem> items) {
        JdLocateIndex index = new JdLocateIndex(items == null ? 0 : items.size());
        if (items == null) {
            return index;
        }
        for (int i = 0; i < items.size(); i++) {
            BossJobItem item = items.get(i);
            if (item == null) {
                continue;
            }
            Located located = new Located(i, item);

            // job_id 优先取采集端明确给的字段（最权威），没有再退到 URL 里抠。
            String jobId = item.getJobId();
            if (jobId == null || jobId.isBlank()) {
                jobId = extractJobId(item.getSourceUrl());
            }
            if (jobId != null && !jobId.isBlank()) {
                index.byJobId.putIfAbsent(jobId.trim().toLowerCase(), located);
            }

            String url = normalizeUrl(item.getSourceUrl());
            if (!url.isEmpty()) {
                index.byUrl.putIfAbsent(url, located);
            }
        }
        return index;
    }

    int size() {
        return size;
    }

    /**
     * 按"库里的 source_url"定位。
     *
     * <p>顺序：先 URL 里抠出的 job_id 精确命中，再整条 URL（去参数/去尾斜杠/小写）比对。
     * 反过来不行 —— 整条 URL 是弱键，先比它会把"URL 里带参数但其实是另一条"的情况
     * 判成命中（虽然概率低，但错了就是往错误的岗位写正文，属于不可接受的那类错）。
     */
    Located find(String sourceUrl) {
        String jobId = extractJobId(sourceUrl);
        if (jobId != null && !jobId.isBlank()) {
            Located hit = byJobId.get(jobId.trim().toLowerCase());
            if (hit != null) {
                return hit;
            }
        }
        return byUrl.get(normalizeUrl(sourceUrl));
    }

    /**
     * 从详情页 URL 里抠 job_id。
     *
     * <p>BOSS：{@code https://www.zhipin.com/job_detail/89e17adbf5f5281d0nF82tm_ElFS.html?ka=search_list_1}
     * → {@code 89e17adbf5f5281d0nF82tm_ElFS}。
     *
     * <p>非 BOSS 平台的 URL 没有 {@code /job_detail/} 段（智联是 {@code positionURL} 整条、
     * 猎聘是卡片 link），此时退回"最后一段去掉扩展名" —— 对它们来说 URL 是唯一凭据，
     * 抠出来的可能是岗位 id、也可能是个 slug，但<b>只要两侧用同一个规则</b>就能对上。
     *
     * @return 抠不出来时返回 null（调用方回落到整条 URL 比较）
     */
    static String extractJobId(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String value = url.trim();
        int cut = value.indexOf('?');
        if (cut >= 0) {
            value = value.substring(0, cut);
        }
        cut = value.indexOf('#');
        if (cut >= 0) {
            value = value.substring(0, cut);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        String tail;
        int mark = value.indexOf(JOB_DETAIL_MARK);
        if (mark >= 0) {
            tail = value.substring(mark + JOB_DETAIL_MARK.length());
        } else {
            int slash = value.lastIndexOf('/');
            if (slash < 0) {
                return null;
            }
            tail = value.substring(slash + 1);
        }
        // 去掉 .html / .htm 之类扩展名
        int dot = tail.lastIndexOf('.');
        if (dot > 0) {
            tail = tail.substring(0, dot);
        }
        return tail.isBlank() ? null : tail;
    }

    /** 去查询串/锚点/尾斜杠并转小写。与 T112 的 {@code normalizeUrl} 同口径。 */
    static String normalizeUrl(String url) {
        if (url == null) {
            return "";
        }
        String value = url.trim();
        int cut = value.indexOf('?');
        if (cut < 0) {
            cut = value.indexOf('#');
        }
        if (cut >= 0) {
            value = value.substring(0, cut);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value.toLowerCase();
    }
}

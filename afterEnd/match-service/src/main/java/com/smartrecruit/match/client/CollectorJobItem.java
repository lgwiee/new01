package com.smartrecruit.match.client;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/** 采集端搜索结果里的一条岗位（只取 T221 展示与打分需要的字段）。 */
@Data
public class CollectorJobItem {

    private String title;
    private String company;
    private String salary;
    private String city;
    private String district;
    private String experience;
    private List<String> skills = Collections.emptyList();
    private List<String> filterMismatch = Collections.emptyList();
    private String sourceUrl;

    /** 平台岗位 id / security_id，只用于拼合成无链接岗位的去重键。 */
    private String platformJobId;
}

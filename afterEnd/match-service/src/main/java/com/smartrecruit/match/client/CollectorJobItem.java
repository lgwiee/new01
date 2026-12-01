package com.smartrecruit.match.client;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/** 采集端搜索结果里的一条岗位。 */
@Data
public class CollectorJobItem {

    private String title;
    private String company;
    private String salary;
    private String city;
    private String district;
    private String experience;
    private String education;
    private String description;
    private String industry;
    private String scale;
    private String stage;
    private List<String> skills = Collections.emptyList();
    private List<String> welfare = Collections.emptyList();
    private List<String> filterMismatch = Collections.emptyList();
    private String sourceUrl;

    /** 平台岗位 id，用于无链接岗位的去重。 */
    private String platformJobId;
    private String securityId;
}

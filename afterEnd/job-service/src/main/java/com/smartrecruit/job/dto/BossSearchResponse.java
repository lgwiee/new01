package com.smartrecruit.job.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * Python 采集端 /api/jobs/search 的统一响应信封。
 */
@Data
public class BossSearchResponse {

    private Boolean ok;

    private String command;

    private List<BossJobItem> data;

    private Pagination pagination;

    private String error;

    @Data
    public static class Pagination {

        private Integer page;

        private Integer pages;

        private Integer count;

        private Integer fetched;

        @JsonProperty("has_more")
        private Boolean hasMore;
    }
}

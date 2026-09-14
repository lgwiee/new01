package com.smartrecruit.job.dto;

import lombok.Data;

@Data
public class JobQueryRequest {

    private String keyword;
    private String city;
    private String experience;
    private String education;
    private Integer page;
    private Integer size;

    /**
     * 职位状态：1=有效（已上线）, 0=失效（已下线）。
     * 仅管理端使用——求职端列表固定只看 status=1，不接受这个参数。
     */
    private Integer status;
}
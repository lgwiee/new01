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
}
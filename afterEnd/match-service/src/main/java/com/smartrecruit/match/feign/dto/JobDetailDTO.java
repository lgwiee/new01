package com.smartrecruit.match.feign.dto;

import lombok.Data;

import java.util.List;

@Data
public class JobDetailDTO {

    private Long id;
    private String title;
    private String companyName;
    private String city;
    private String salaryRange;
    private String experienceRequired;
    private String educationRequired;
    private String description;
    private String welfare;
    private List<String> skills;
}

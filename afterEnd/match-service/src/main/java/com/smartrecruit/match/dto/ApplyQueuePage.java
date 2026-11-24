package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/** GET /api/apply/queue 的分页信封（页面要同时拿到 records 与 total）。 */
@Data
public class ApplyQueuePage {

    private List<ApplyQueueView> records = Collections.emptyList();
    private long total;
    private int page;
    private int size;
}

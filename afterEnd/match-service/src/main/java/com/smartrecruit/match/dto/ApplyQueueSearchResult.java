package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/** POST /api/apply/queue/search 的返回：batchId / found / newCount / items。 */
@Data
public class ApplyQueueSearchResult {

    private String batchId;
    private int found;
    private int newCount;
    private List<ApplyQueueView> items = Collections.emptyList();
}

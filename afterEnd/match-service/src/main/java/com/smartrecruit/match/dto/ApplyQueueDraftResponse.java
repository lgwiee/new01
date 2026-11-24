package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/** POST /api/apply/queue/{id}/draft 的返回（复用 T211 的 greeting + usedFacts）。 */
@Data
public class ApplyQueueDraftResponse {

    private String greeting;
    private List<String> usedFacts = Collections.emptyList();

    /** true 表示没走 AI（零重合 / 未命中库内岗位 / AI 不可用），用了中性模板。 */
    private boolean fallback;

    private String note;
}

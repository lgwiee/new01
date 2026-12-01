package com.smartrecruit.common.job;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** Public posting fields passed from a platform search to the existing job importer. */
public record SearchJobIngestBatch(String platform, List<Posting> jobs) {

    public static final String PATH = "/internal/job/search-ingest";
    public static final String SIGNATURE_HEADER = "X-SR-Search-Job-Signature";
    public static final int MAX_JOBS = 100;
    public static final int MAX_BYTES = 4 * 1024 * 1024;

    public record Posting(@JsonProperty("source_url") String sourceUrl,
                          @JsonProperty("security_id") String securityId,
                          String title, String company, String city, String district, String salary,
                          String experience, String education, List<String> skills, String description,
                          String industry, String scale, String stage, List<String> welfare) {
    }

    public record Receipt(int inserted, int duplicated, int backfilled, int failed, int guardRejected) {
    }
}

package com.smartrecruit.job.service;

import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;

/**
 * 岗位采集入库服务：调用 Python 采集端抓取职位，去重后写入 job / job_skill / spider_log。
 */
public interface JobIngestService {

    IngestResponse ingest(IngestRequest request);
}

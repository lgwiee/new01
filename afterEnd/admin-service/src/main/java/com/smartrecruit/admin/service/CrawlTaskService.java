package com.smartrecruit.admin.service;

import com.smartrecruit.admin.dto.CrawlStartRequest;
import com.smartrecruit.admin.entity.CrawlTask;

import java.util.List;

public interface CrawlTaskService {

    /**
     * 创建并异步启动一个采集任务。
     *
     * <p>立即返回刚创建的任务（状态为"运行中"），实际抓取在后台线程里跑，
     * 前端靠轮询 /tasks 看进度。
     */
    CrawlTask start(CrawlStartRequest request);

    /**
     * 请求停止任务。不会立刻把状态改成已停止——真正的停止发生在
     * 执行线程处理完当前页、下一次检查标记的时候，避免留下写了一半的数据。
     */
    void stop(Long taskId);

    /** 全部采集任务，最新的在前。 */
    List<CrawlTask> listTasks();
}

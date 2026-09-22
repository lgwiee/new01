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
     *
     * @param request       采集条件
     * @param authorization 发起这次请求的<b>原始 Authorization 头</b>（T56）。
     *                      后台任务要把招聘岗位写进库，而 {@code POST /api/job/ingest}
     *                      现在要求 role=1 —— 执行线程里没有请求上下文，
     *                      {@code FeignAuthPropagationInterceptor}（ThreadLocal）救不了它，
     *                      所以必须在这里<b>把身份往后台任务里传一趟</b>。
     *                      可以是 null（脚本直连等场景），那下游就按匿名处理并被拦下，
     *                      <b>绝不替它伪造一个管理员身份</b>。
     */
    CrawlTask start(CrawlStartRequest request, String authorization);

    /**
     * 请求停止任务。不会立刻把状态改成已停止——真正的停止发生在
     * 执行线程处理完当前页、下一次检查标记的时候，避免留下写了一半的数据。
     */
    void stop(Long taskId);

    /** 全部采集任务，最新的在前。 */
    List<CrawlTask> listTasks();
}

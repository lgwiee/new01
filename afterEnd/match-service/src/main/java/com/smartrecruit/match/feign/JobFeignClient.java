package com.smartrecruit.match.feign;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.JobPageDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "job-service", path = "/api/job")
public interface JobFeignClient {

    @GetMapping("/detail/{jobId}")
    Result<JobDetailDTO> getJobDetail(@PathVariable("jobId") Long jobId);

    /**
     * 拉取在招岗位列表，供批量推荐使用。
     *
     * <p>复用 job-service 已有的 {@code GET /api/job/list}：该端点内部固定
     * {@code WHERE status = 1}，正合推荐场景"只推在招岗位"的要求，
     * 不必在 job-service 另开一个内部专用端点。
     *
     * <p>返回的是 MyBatis-Plus {@code IPage} 的 JSON，用 {@link JobPageDTO}
     * 承接——IPage 是接口，Jackson 无法直接实例化（原因见该类注释）。
     *
     * <p><b>T117：这里必须显式传 {@code dedupe=false}。</b>
     * 那个端点的 {@code dedupe} 参数默认是 true（求职端列表不该出现重复卡），
     * 但推荐要的是<b>真实行</b>：
     * <ul>
     *   <li>推荐结果按 job id 落 {@code match_record}，聚合后拿到的只是代表行，
     *       被合并掉的同城岗位会直接从候选池里消失 —— 推荐覆盖面变小；</li>
     *   <li>{@code page.getTotal()} 在聚合后是"卡片数"，用它判断"是否拉完"会提前退出。</li>
     * </ul>
     * 所以这里把开关关掉，推荐看到的数据与 T117 之前<b>逐字一致</b>。
     * 要让推荐也去重，得单独评估（那会改变推荐结果的集合，不属于"展示层"改动）。
     */
    @GetMapping("/list")
    Result<JobPageDTO> searchOnSaleJobs(@RequestParam("page") Integer page,
                                        @RequestParam("size") Integer size,
                                        @RequestParam(value = "dedupe", required = false) Boolean dedupe);
}

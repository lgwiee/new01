package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.dto.ApplicationCreateRequest;
import com.smartrecruit.match.dto.ApplicationHealthReport;
import com.smartrecruit.match.dto.ApplicationStatusUpdateRequest;
import com.smartrecruit.match.dto.ApplicationView;

import java.util.List;

/**
 * 投递流水线（T16/P3）。
 *
 * <p>所有方法的第一个参数都是 {@code userId}，且**只能来自 Authorization 头**：
 * 身份不进请求体，越权修改一律拒绝。这样"改别人的投递"这件事在接口层就没有入口。
 */
public interface ApplicationService {

    /** 当前用户的投递列表（可按状态筛选，{@code statusFilter} 可空）。 */
    List<ApplicationView> list(Long userId, String statusFilter);

    /** 把岗位加进流水线；同岗位已存在时拒绝（去重第一层）。 */
    ApplicationView create(Long userId, ApplicationCreateRequest request);

    /** 打开同岗位的既有记录，若尚未入线则新建待投递记录。 */
    ApplicationView track(Long userId, ApplicationCreateRequest request);

    /** 状态切换；非法迁移在这里被拒（P3 的核心校验）。 */
    ApplicationView changeStatus(Long userId, Long applicationId, ApplicationStatusUpdateRequest request);

    /** 删除一条投递（只允许删自己的）。 */
    void delete(Long userId, Long applicationId);

    /** 流水线健康检查：同岗位重复、状态非法值、长时间无更新、时间线倒置。 */
    ApplicationHealthReport health(Long userId);

    /**
     * T229：AI 找岗发送成功后，把这次投递落进站内数据（幂等）。实现见
     * {@code AiApplicationLandingService} —— 岗位落库（方案 A，最小字段集，T116 判重）、
     * 回填 {@code apply_queue.job_id}、upsert 一条 {@code status=APPLIED / source=AI} 的投递记录，
     * 三件事在<b>同一个事务</b>里，同生共死。
     *
     * <p>两个调用方：{@code send()} 在队列行写成 SENT 之后；对账补记接口（给本单之前就发出去的行、
     * 以及人工对账改成 SENT 的行用）。<b>重复调用多少次，同一用户同一岗位都只有一条</b>投递记录。
     *
     * <p>已存在的投递记录只更新、不新建：状态只前进不回退（PENDING → APPLIED，之后的进度不动），
     * {@code applied_at} 为空才补，{@code source} 改为 AI，
     * 备注只在原值为空或本来就是 AI 写的时候才替换（用户自己填的面试备注永远保留）。
     *
     * <p>队列行<b>不是 SENT 一律拒绝</b>（发送失败不产生投递记录）；这一条在实现里判，
     * 不依赖调用方。
     *
     * @param queueId      队列行 id（按 id 重新读取，保证读到的是已提交的 SENT 行）
     * @param alreadySent  true = 409「24 小时内已发过」对账（不是本次发的），note 里会写明
     * @throws IllegalArgumentException 队列行不存在 / 不是本人的 / 状态不是 SENT / 链接不是可识别的 BOSS 职位链接
     */
    AiLandingResult landSentApplication(Long userId, Long queueId, boolean alreadySent);
}

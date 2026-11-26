package com.smartrecruit.match.service;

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
}

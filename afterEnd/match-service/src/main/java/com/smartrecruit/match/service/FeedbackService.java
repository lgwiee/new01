package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.FeedbackRequest;

/**
 * 问题反馈轻量版（T78 ②，方案甲）。
 *
 * <p><b>不新增表</b>：反馈写进既有的 {@code notification}，只是<b>方向反过来</b> ——
 * 收件人是管理员（{@code role=1} 的账号），而不是提交者自己。
 * 这样管理员的「站内通知」页天然就是反馈收件箱，不需要任何新页面或新查询能力。
 */
public interface FeedbackService {

    /**
     * 受理一条反馈，并给每个可接收的管理员写一条通知。
     *
     * @param request  反馈内容（{@code type} 必须在白名单内、{@code content} 必填且 ≤500）
     * @param userId   提交者 id（**由 Controller 从 token 解析**）
     * @param username 提交者昵称（同上；仅用于通知标题，缺失时回落成 "用户#id"）
     * @return 实际写入的通知条数（= 收到反馈的管理员数）
     * @throws IllegalArgumentException 参数不合法（类型不在白名单 / 正文为空或超长）
     * @throws IllegalStateException    系统里没有可接收的管理员（**不静默丢弃**）
     */
    int submit(FeedbackRequest request, Long userId, String username);
}

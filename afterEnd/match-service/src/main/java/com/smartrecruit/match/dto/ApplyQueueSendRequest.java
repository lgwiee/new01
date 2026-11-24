package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * POST /api/apply/queue/{id}/send 的请求体。
 *
 * <p><b>{@code confirm=true} 是唯一的发送闸门</b>：前端必须在弹窗里展示完整文案后
 * 才允许置 true；服务端缺这个字段一律拒绝，没有任何"默认确认"。
 */
@Data
public class ApplyQueueSendRequest {

    private Boolean confirm;
}

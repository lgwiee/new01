package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 招呼语草稿请求（T211）。
 *
 * <p>只有两个 id，<b>没有</b> userId / 平台 / 会话 id —— 这个接口不接触任何招聘平台的
 * 登录态，也没有"发给谁"的概念。请求体里没有的字段，代码里就不可能出现。
 */
@Data
public class GreetingDraftRequest {

    private Long resumeId;

    private Long jobId;
}

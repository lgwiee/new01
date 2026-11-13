package com.smartrecruit.match.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端「发通知」的请求体（T193 §C）。
 *
 * <p><b>接收人只由服务端按范围解析</b>：{@code userIds} 只是"指定用户"范围的选择条件，
 * 不是"随便给谁塞一条通知"的通用参数；最终名单一定重新查 {@code sys_user} 得到，
 * 不存在的前端传进来的 id 会被静默忽略（预览人数也就跟着变，二次确认时看得见）。
 *
 * <p>时间用 {@code yyyy-MM-dd HH:mm:ss}：Element Plus 的日期选择器默认就是这个格式，
 * 而 Jackson 默认只认 ISO（带 T）。这里显式声明，省得前端为了适配后端去拼字符串。
 */
@Data
public class AnnouncementRequest {

    /** ALL / ROLE / USERS。 */
    private String scope;

    /** ROLE 时的角色值（"0" 求职者 / "1" 管理员）。 */
    private String role;

    /** USERS 时选中的用户 id。 */
    private List<Long> userIds;

    private String title;

    private String content;

    /** 可选站内跳转，如 /seeker/jobs?open=318。 */
    private String linkUrl;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime validFrom;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime validTo;

    /** true=立即发放；false=SCHEDULED 只存不发（工单：不要自动定时群发）。 */
    private Boolean sendNow;

    /** 只作记录，不触发任何自动发送。 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime scheduledAt;
}

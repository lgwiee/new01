package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * POST /api/apply/queue/{id}/send 的请求体。
 *
 * <p><b>{@code confirm=true} 是发送的闸门，但不只是它</b>。T222 ② 之前只有这一个布尔，
 * 于是"用户确认的那份文案"和"实际发出去的文案"之间没有任何绑定关系：
 * 确认弹窗在打开那一刻渲染文案 A，只要期间有人（重新生成草稿 / 另一个标签页改写）
 * 把库里的 {@code greeting} 改成了 B，点确认后发出去的就是 <b>B</b> ——
 * 用户从头到尾没见过它。这在"代用户对外说话"的场景里是不能接受的：
 * 授权的是 A，执行的是 B。
 *
 * <p>所以请求体必须是<b>三重绑定</b>（缺一不可）：
 * <ol>
 *   <li>{@code confirm=true}：用户点过确认；</li>
 *   <li>{@code greeting}：<b>弹窗里展示给用户看的那份全文</b>（快照，不是让后端去库里再读一遍）；</li>
 *   <li>{@code greetingHash}：SHA-256(greeting) 的 hex 小写，防止 {@code greeting} 在
 *       传输/组装环节被改动而没人发现（同时也让"这份文本"有一个可比对的短指纹进日志）。</li>
 * </ol>
 *
 * <p>服务端拿这两项与<b>库内当前 {@code greeting}</b> 逐字比对：不一致就 409 且<b>不发送</b>
 * （见 {@code ApplyQueueServiceImpl#send}）。三个字段都是<b>新增</b>的，
 * 既有 {@code confirm} 的语义一个字都没改。
 */
@Data
public class ApplyQueueSendRequest {

    /** 用户是否在弹窗里点过「确认发送这一条」。缺省/非 true 一律不发。 */
    private Boolean confirm;

    /** 弹窗里展示给用户的那份全文（快照）。发送前必须与库内 greeting 逐字一致。 */
    private String greeting;

    /** SHA-256(greeting) 的十六进制小写串（64 字符）。 */
    private String greetingHash;
}

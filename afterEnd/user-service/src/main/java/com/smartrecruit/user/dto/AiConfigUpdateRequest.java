package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * {@code PUT /api/user/ai-config} 的请求体。
 *
 * <h3>apiKey 的三态（T100 修正，前端必须照此发送）</h3>
 * <ul>
 *   <li>{@code apiKey} 字段<b>缺失 / 为 {@code null}</b> → <b>保持不变</b>
 *       （T100 之前这里是"清除"，代价太大，见下）；</li>
 *   <li>{@code apiKey} 为空字符串 {@code ""} → <b>保持不变</b>
 *       （输入框留空 = 只改 model/baseUrl）；</li>
 *   <li>{@code apiKey} 等于 {@code "__CLEAR__"} → <b>清除</b>已保存的 Key，
 *       这是<b>唯一</b>的清除方式；</li>
 *   <li>其它非空字符串 → 覆盖保存（服务端 AES/GCM 加密后入库）。</li>
 * </ul>
 *
 * <h3>为什么要改（T100 / 任务1 的实测事故）</h3>
 * 改前三态是「空串=不改 / {@code null}=清除 / {@code __CLEAR__}=清除」。
 * 而 JSON 里<b>整个字段缺失</b>会被反序列化成 {@code null} —— 于是
 * {@code {"model":"deepseek-chat"}} 这种"我只想改模型名"的请求，
 * 会把默认通道保存的 Key 一起清掉。实测：用真实智谱 Key 配好后，
 * 发一次只带 model 的 PUT，Key 就没了。
 *
 * <p>把"字段缺失"解释成"删除凭证"，是一个<b>以省略为破坏</b>的默认值 ——
 * HTTP PUT 在别的项目里常被当作"整体替换"，但本接口的语义一直是"局部更新"，
 * 局部更新里缺字段只能等于"不动"。所以 T100 起，{@code null} 与空串同义，
 * 清除必须显式写 {@code "__CLEAR__"}。
 *
 * <p>兼容性：{@code {"apiKey":"__CLEAR__"}} 仍然清除（老前端的清除按钮发的就是这个值）。
 * 唯一的行为变化是：旧版把 {@code null} 当清除，现在不再清除 —— 这正是本次要修的 bug。
 */
@Data
public class AiConfigUpdateRequest {

    private String provider;

    private String baseUrl;

    private String model;

    /** 见类注释的三态。 */
    private String apiKey;

    /** 显式清除 Key 的<b>唯一</b>标记（{@code null} 不再表示清除）。 */
    public static final String CLEAR_FLAG = "__CLEAR__";
}

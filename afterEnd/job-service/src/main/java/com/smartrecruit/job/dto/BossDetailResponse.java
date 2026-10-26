package com.smartrecruit.job.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/**
 * 采集端 {@code GET /api/jobs/detail} 的响应信封（T113）。
 *
 * <h3>为什么不复用 {@link BossSearchResponse}</h3>
 * 两者的 {@code error} 形状不一样：search 的 {@code error} 是字符串（{@code null} 或一句话），
 * detail 的是对象 {@code {"code": "TIMEOUT", "message": "..."}} —— 一个字段两种类型，
 * 复用同一个类只能靠 {@code Object} 兜住，而那会把"解析失败"变成运行期
 * {@code ClassCastException}。分开两个 DTO，各自形状写死。
 *
 * <p>{@code data} 直接复用 {@link BossJobItem}：采集端给的键名（{@code security_id} /
 * {@code description}）与列表 item 完全一致，多出来的 {@code length} 会被 Jackson 忽略
 * （Spring Boot 默认关掉了 {@code FAIL_ON_UNKNOWN_PROPERTIES}）。
 * 这样 {@code resolveJdText} 那条判定链对"列表来的"和"详情来的"是<b>同一份代码</b>，
 * 不会出现"批量能补、点名补不上"的分叉。
 *
 * <h3>T123：为什么要多解一个 {@code diagnostics}</h3>
 * 采集端对"这条岗位真的没了"和"解析不中/被封"给的是<b>同一个 ok=false</b>，
 * 只有 {@code error.code} 与 {@code error.diagnostics.http_status} 能把它们分开：
 * <pre>
 * {"ok":false,"error":{"code":"NOT_FOUND","message":"职位不存在或已下线/暂停招聘",
 *   "diagnostics":{"http_status":404,"title":"猎聘:LiePin.com","page_len":4843,"template":""}}}
 * </pre>
 * T123 要拿"404"当<b>硬证据</b>去改 {@code job.status}，而这个判断一旦靠文案
 * （{@code message.contains("不存在")}）就会在采集端改一个字之后静默失效 ——
 * 那时会变成"该下架的没下架"，没人会发现。所以把 diagnostics 解出来，
 * 让证据本身（HTTP 状态码）参与决策。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class BossDetailResponse {

    private Boolean ok;

    private String command;

    private BossJobItem data;

    private ErrorInfo error;

    /** 采集端的错误对象。 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ErrorInfo {

        /** 失败码：TIMEOUT / EMPTY_OUTPUT / PARSE_ERROR / NOT_FOUND / TEMPLATE_UNKNOWN … */
        private String code;

        private String message;

        /** 采集端补的"人话"细节（截断 300 字符，不含页面原文）。 */
        private String detail;

        /** 可复现的失败证据（T122 起采集端透出）。 */
        private Diagnostics diagnostics;

        /** 拼一句人话，给异常消息用。public 是因为调用方在 client 包。 */
        public String describe() {
            if (code == null) {
                return message == null ? "未知错误" : message;
            }
            return message == null ? code : code + "：" + message;
        }

        /**
         * 失败时那个页面的 HTTP 状态码；没有 diagnostics（老采集端 / 其它错误）时为 null。
         *
         * <p><b>返回 null 与返回 200 意义完全不同</b>：null 是"不知道"，
         * 200 是"页面正常返回、只是模板不认识"。调用方必须把 null 当"证据不足"处理，
         * 不能顺手当成 404。
         */
        public Integer httpStatus() {
            return diagnostics == null ? null : diagnostics.getHttpStatus();
        }

        /** 页面模板标识；{@code job-expired} = 猎聘的"已下线"模板，空串 = 没识别出模板。 */
        public String template() {
            return diagnostics == null ? null : diagnostics.getTemplate();
        }
    }

    /**
     * 采集端失败时的证据块（T122）。
     *
     * <p>字段名是采集端定的 snake_case，逐个 {@code @JsonProperty} 写死：
     * 本项目的 Jackson 没开全局 SNAKE_CASE 策略，不写就永远解不出来，
     * 而 {@code httpStatus} 解不出来时是 null —— 表现为"所有 NOT_FOUND 都不带证据"，
     * 看上去像采集端没给，极难排查。
     */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Diagnostics {

        @JsonProperty("http_status")
        private Integer httpStatus;

        private String title;

        @JsonProperty("page_len")
        private Integer pageLen;

        private String template;
    }
}

package com.smartrecruit.job.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * Python 采集端 /api/jobs/search 的统一响应信封。
 */
@Data
public class BossSearchResponse {

    private Boolean ok;

    private String command;

    private List<BossJobItem> data;

    private Pagination pagination;

    private String error;

    @Data
    public static class Pagination {

        private Integer page;

        private Integer pages;

        private Integer count;

        private Integer fetched;

        @JsonProperty("has_more")
        private Boolean hasMore;

        /**
         * 采集端对「详情补 JD」的自述（T157）。
         *
         * <p>采集端 {@code api_server.py} 在开了 {@code with_detail} 时，会把
         * {@code pagination.detail} 一起返回；没开时该键为 {@code null}。
         * <b>字段缺失必须让本字段为 null，行为与 T157 之前逐字一致</b>——
         * 老版本采集端不返回这个键，DTO 不许多出一个非空默认值来改变调用方的判断分支。
         */
        private Detail detail;
    }

    /**
     * {@code pagination.detail}：这一页的详情执行情况（T157）。
     *
     * <p>为什么要专门建模而不是继续用 {@code Map}：采集端已经把这些数算好了，
     * T157 之前是 Java 侧没人接 —— 于是"15 条 detail 全失败"在任务记录上长得和
     * "没开带 JD 采集"一模一样，只能退化成一句 {@code UNKNOWN}。
     */
    @Data
    public static class Detail {

        /** 本次是否真的走了详情补录；关闭时为 {@code false} 甚至该键缺失。 */
        private Boolean enabled;

        /** 真实发出的详情请求数（拿不到引用键被采集端跳过的不计入）。 */
        private Integer attempted;

        /** 其中成功拿到正文的条数。 */
        private Integer ok;

        /** 其中失败的条数。 */
        private Integer failed;

        /**
         * 安全阀触发原因，采集端已写成人话
         * （如"第 N 条详情返回 37（限流/风控/掉登录），已立即停止"）。
         *
         * <p>非空 = 这一页的 detail 是<b>被主动掐断</b>的，不是正常跑完。
         * 它是"为什么这批 JD 是空的"的最终答案，所以拼 error_message 时优先级高于单条错误。
         */
        private String aborted;
    }
}

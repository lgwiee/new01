package com.smartrecruit.admin.config;

import feign.Request;
import org.springframework.context.annotation.Bean;

import java.util.concurrent.TimeUnit;

/**
 * 只给 {@code JobJdBackfillClient} 用的 Feign 超时配置（T112/B）。
 *
 * <h3>为什么需要单独一份</h3>
 * {@code POST /api/admin/jobs/backfill-jd} 是<b>同步跑完才返回</b>的慢接口：
 * 每条岗位 1~2 次列表请求 + 最坏 10 次详情请求，条与条之间还要等 15~25s。
 * 10 条岗位的量级是<b>十几分钟</b>，而 OpenFeign 的默认读超时是 <b>60 秒</b> ——
 * 用它必然超时，而且现象很难看：job-service 还在老老实实补 JD（数据最后是补上了），
 * 管理端却拿到一个 read timed out，看起来像"失败了"。
 *
 * <h3>为什么不去改全局 default 超时</h3>
 * 那会让<b>所有</b> Feign 调用一旦下游卡住就挂 30 分钟。本单只放宽这一条链路：
 * 慢的只有它，别的都该继续 60 秒就报错。
 *
 * <h3>为什么这个类没有 @Configuration</h3>
 * 它被 {@code @FeignClient(configuration = ...)} 引用，Feign 会为这个客户端建
 * <b>子上下文</b>再注册它。如果加上 {@code @Configuration}，它同时会被组件扫描到，
 * 那个 {@link Request.Options} 就会变成<b>全局默认</b> —— 正好和上面那条理由相反。
 * （Feign 官方文档里的同类配置也是不带 {@code @Configuration} 的写法。）
 */
public class JdBackfillFeignConfig {

    /**
     * 连接 10 秒（本机直连，超了就是服务没起来），读取 30 分钟。
     *
     * <p>30 分钟不是拍脑袋：10 条岗位 × 最坏（2 次列表 ≈ 40s + 10 次详情 × 25s = 250s
     * + 条间等待 25s）≈ 50 分钟会超 —— 但那种最坏情况（每条都排在第 10 位）
     * 在实际数据里极少见，且真遇到时接口会逐条返回 failed，<b>处理到哪条算哪条</b>，
     * 超时也只影响"取结果"，不影响已经落库的数据（每条独立提交）。
     * 要彻底解决就该改成异步任务 + 进度查询，那是另一个工单的范围。
     */
    @Bean
    public Request.Options jdBackfillRequestOptions() {
        return new Request.Options(10, TimeUnit.SECONDS, 30, TimeUnit.MINUTES, true);
    }
}

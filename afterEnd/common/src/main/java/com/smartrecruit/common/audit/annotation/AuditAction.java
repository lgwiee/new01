package com.smartrecruit.common.audit.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * D 级危险操作的审计标记（T217）。
 *
 * <p>切面在 common，admin / job / match 三个服务共用同一份；本注解只声明
 * "这是什么动作、作用在哪类对象上"，不承载任何业务逻辑。
 *
 * <p><b>级别定义不要在代码里另起一套</b>：{@link #level()} 默认 {@code "D"}，
 * 与 {@code docs/04-权限与审计.md} §1 三级定义一致；本单只审计 D 级。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface AuditAction {

    /** 语义化动作码，如 {@code JOB_CONFIRM_OFFLINE} / {@code ANNOUNCEMENT_SEND}。 */
    String action();

    /** 权限级别，默认 D；不要在本单里自行新增或改写级别定义。 */
    String level() default "D";

    /** 目标类型：JOB / USER / ANNOUNCEMENT / CRAWL_TASK / REPORT。 */
    String target();

    /**
     * 目标 id 的参数名（可写 {@code @PathVariable} 的 value，如 {@code "jobId"}）。
     *
     * <p>留空时按以下顺序兜底：① 第一个 {@code @PathVariable}；
     * ② 第一个 Long/Integer 参数；③ 不记（null）。
     */
    String targetIdParam() default "";
}

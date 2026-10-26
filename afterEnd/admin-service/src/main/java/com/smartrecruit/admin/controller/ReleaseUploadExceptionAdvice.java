package com.smartrecruit.admin.controller;

import com.smartrecruit.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * 发布包超过容器上限时的可读答复（T128）。
 *
 * <h3>为什么需要一个单独的 Advice</h3>
 * {@code spring.servlet.multipart.max-file-size} 是<b>容器层</b>的限制，
 * 超限时 Tomcat 在进 Controller 之前就抛 {@link MaxUploadSizeExceededException}，
 * 方法体里一行都执行不到。而 common 的 {@code GlobalExceptionHandler} 兜的是
 * {@code Exception} —— 它会把这件事变成"HTTP 200 + code 500 + 系统异常"，
 * 页面上只会看到一句无用的"系统异常"，管理员根本不知道是"包太大"。
 *
 * <p>所以这里补一条更具体的处理：HTTP 413 + 一句写明两个档位的话。
 *
 * <h3>为什么 @Order(HIGHEST_PRECEDENCE) 不能省</h3>
 * 多个 {@code @ControllerAdvice} 时，Spring 按顺序找第一个"能处理这个异常"的 Advice。
 * common 的 Advice 没有 @Order（等价于最低优先级），但它写的是 {@code Exception}，
 * 覆盖面极广。若本类也按默认顺序注册，会排到它后面，永远轮不到 ——
 * 加了最高优先级才保证"更具体的这条"先命中。
 *
 * <p>影响面：只捕获"上传超限"这一类异常，admin-service 里也没有别的 multipart 端点，
 * 所以不改变任何既有接口的行为。
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class ReleaseUploadExceptionAdvice {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleMaxUploadSize(MaxUploadSizeExceededException e) {
        String message = "上传的文件超过服务端上限（App 包 ≤ 20MB、Runtime 包 ≤ 400MB）："
                + "请确认传的是对应层的 zip，而不是误选了别的文件";
        log.warn("发布包上传被容器拒绝（超过 multipart 上限）：{}", e.getMessage());
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Result.error(HttpStatus.PAYLOAD_TOO_LARGE.value(), message));
    }
}

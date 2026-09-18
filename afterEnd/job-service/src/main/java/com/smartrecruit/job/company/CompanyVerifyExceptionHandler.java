package com.smartrecruit.job.company;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * T29 专用异常映射：把"超过批量上限"映射成<b>真实的 HTTP 400</b>。
 *
 * <p>与 common 的 {@code GlobalExceptionHandler} 的分工：
 * 全局处理器管的是"请求已受理、业务上不同意"（HTTP 200 + body.code），
 * 这是全项目的统一约定。而超限属于"请求本身不该被受理"，用 HTTP 400 表达。
 *
 * <p>Spring 按异常类型的<b>具体程度</b>选处理器，所以这个精确匹配
 * {@link CompanyVerifyLimitException} 的方法会赢过全局那个匹配
 * {@code RuntimeException} 的方法，与两个 advice 的注册顺序无关。
 */
@Slf4j
@RestControllerAdvice
public class CompanyVerifyExceptionHandler {

    @ExceptionHandler(CompanyVerifyLimitException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleLimit(CompanyVerifyLimitException e) {
        // 不打堆栈：这是调用方传参问题，打堆栈只会把日志淹掉
        log.warn("批量核验超限：{}", e.getMessage());
        return Result.error(ResultCode.BAD_REQUEST.getCode(), e.getMessage());
    }
}

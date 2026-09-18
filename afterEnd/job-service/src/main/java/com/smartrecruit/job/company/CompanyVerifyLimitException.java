package com.smartrecruit.job.company;

/**
 * 批量核验超过单次上限时抛出。
 *
 * <p><b>为什么单独建一个异常类型，而不是复用 IllegalArgumentException：</b>
 * {@code IllegalArgumentException} 在 common 的全局处理器里被映射成
 * "HTTP 200 + 响应体 code=400"（全项目所有参数校验都这样）。
 * 而这个接口要返回**真实的 HTTP 400** —— 它是一次"这个请求我拒绝受理"，
 * 不是"请求受理了但业务上不同意"。
 *
 * <p>单独一个类型，就能让 job-service 自己的 advice 精确接管它，
 * 不必去改 common 的全局处理器（那会影响另外五个服务，动一个接口的
 * 返回值语义不该有那种波及面）。
 */
public class CompanyVerifyLimitException extends RuntimeException {

    public CompanyVerifyLimitException(String message) {
        super(message);
    }
}

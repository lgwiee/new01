package com.smartrecruit.resume.service;

/**
 * 简历解析（异步）。
 *
 * <p>从 ResumeService 里单独拆出来是有原因的：
 * 原来 parseResumeAsync 是 ResumeServiceImpl 的内部方法，uploadResume 里直接 this.parseResumeAsync(...)
 * 属于"同类内部自调用"，绕不过 Spring 的 AOP 代理，@Async 根本不生效——
 * 解析是同步跑的。接了 DeepSeek 之后一次解析要十几秒，同步跑会把上传接口卡死，
 * 所以拆成独立 Bean，让代理能拦到。
 */
public interface ResumeParseService {

    /**
     * 异步解析指定简历：提取正文 -> 调 AI -> 落库。
     * 失败时把 resume.parse_status 置为 2，不向上抛异常（调用方在另一个线程）。
     */
    void parseAsync(Long resumeId);
}

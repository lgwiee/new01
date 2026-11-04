package com.smartrecruit.common.exception;

import com.smartrecruit.common.result.ResultCode;

/**
 * 带业务码的业务失败（T171）。
 *
 * <h3>为什么要有这个类型</h3>
 * 改前项目里两类失败混在一起：{@code throw new RuntimeException("简历不存在")} 这类
 * <b>可预期的业务结果</b>，和真正在服务器上炸掉的异常，被 {@code GlobalExceptionHandler}
 * 的同一个兜底方法接住 —— 前者拿到的是 {@code Result.error(e.getMessage())}，
 * 那一行固定用 {@code ResultCode.ERROR.getCode()}，也就是 <b>code=500 / HTTP 500</b>。
 * <p>后果不是"文案不好看"，而是监控口径被污染：用户把密码打错、点了一份已删除的简历，
 * 在 SLO 图上都记成"服务器故障"。业务码（602/700/800…）本来就已经在
 * {@link ResultCode} 里定义好了，只是历史上借 {@code RuntimeException} 这条通道传，
 * 这个类型把"码"和"消息"一起带上，让上层能原样翻成对应的语义。
 *
 * <h3>为什么继承 {@code RuntimeException} 而不是受检异常</h3>
 * <b>事务语义</b>：本项目大量 service 方法带 {@code @Transactional(rollbackFor = Exception.class)}，
 * 现有抛出点全是 {@code RuntimeException}。改成受检异常会强制每个调用方加 {@code throws}，
 * 且一旦有人在调用链中间 {@code catch} 掉，回滚就静默失效。保持非受检 = 回滚行为一行都没变，
 * 这是本单"只改对外语义、不改内部契约"的关键一条。
 *
 * <h3>码与 HTTP 状态的关系</h3>
 * 本类只负责<b>带码</b>；"业务码该配哪个 HTTP 状态"统一由
 * {@code ResultStatusAdvice} 里那张表决定（600→404、602→401、700→404、800→404…）。
 * 两处分工的原因：Feign 与 {@code /internal/**} 通道要求 HTTP 恒 200 + body.code 表达结果，
 * 若把 HTTP 状态写死在异常里，那两条通道就没法豁免了。
 *
 * <p><b>⚠️ 消息文案是接口契约的一部分</b>：{@code GlobalExceptionHandler} 会把
 * {@link #getMessage()} 原样回给调用方。现有抛出点改成 {@code new BusinessException(X)}
 * 时消息取自 {@link ResultCode#getMessage()}，与改前的
 * {@code new RuntimeException(ResultCode.X.getMessage())} <b>逐字相同</b>；
 * 需要保留原有自定义文案的（例如"该用户名已被占用"）走两参构造，别顺手"优化"措辞。
 */
public class BusinessException extends RuntimeException {

    /** 业务码来源。存枚举而不是存 int，是为了让调用方在 catch 时仍能按语义判断。 */
    private final ResultCode resultCode;

    /**
     * 用业务码自带的标准文案。
     *
     * <p>等价于改前的 {@code new RuntimeException(ResultCode.X.getMessage())}，
     * 只是额外带上了码 —— <b>文案一个字都没变</b>。
     */
    public BusinessException(ResultCode resultCode) {
        super(resultCode == null ? null : resultCode.getMessage());
        if (resultCode == null) {
            throw new IllegalArgumentException("BusinessException 的 resultCode 不能为 null");
        }
        this.resultCode = resultCode;
    }

    /**
     * 用自定义文案，但码仍取给定业务码。
     *
     * <p>用于"码是 601（用户名已占用），但文案是项目里原本那句『该用户名已被占用』"这类情况：
     * 文案保持不变，只是把 500 换成 601。
     */
    public BusinessException(ResultCode resultCode, String message) {
        super(message);
        if (resultCode == null) {
            throw new IllegalArgumentException("BusinessException 的 resultCode 不能为 null");
        }
        this.resultCode = resultCode;
    }

    public ResultCode getResultCode() {
        return resultCode;
    }

    /** 业务码数值（600/602/700…），不是 HTTP 状态码。 */
    public Integer getCode() {
        return resultCode.getCode();
    }
}

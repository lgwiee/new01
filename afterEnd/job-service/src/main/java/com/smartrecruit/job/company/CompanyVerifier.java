package com.smartrecruit.job.company;

/**
 * 工商主体核验器。<b>可降级</b>是它唯一的设计约束。
 *
 * <p><b>为什么先定接口再定实现：</b>默认实现 {@link NoopCompanyVerifier} 永远返回
 * "无法核验"，系统在没有天眼AI 凭证、没装 CLI、甚至网络不通的机器上照常运行 ——
 * 可信度分级是本地规则算的，不依赖任何外部服务。外部核验只是<b>可选的加强证据</b>，
 * 不是主流程的一环。这样"核验挂了"永远不会变成"系统挂了"。
 *
 * <p><b>契约（实现必须遵守）：</b>
 * <ul>
 *   <li><b>永不抛异常。</b>失败、超时、限流、无凭证，一律返回
 *       {@code status = UNKNOWN} 的结果对象，把原因写进 {@code note}。</li>
 *   <li><b>永不返回 null。</b>调用方不做 null 判断。</li>
 *   <li><b>不并发。</b>实现内部串行化，避免额度突刺。</li>
 * </ul>
 */
public interface CompanyVerifier {

    /**
     * 核验一家公司的工商主体。
     *
     * @param companyName 库内公司名（可能是简称，如「慧博云通」）
     * @return 核验结果，永不为 null
     */
    CompanyVerification verify(String companyName);
}

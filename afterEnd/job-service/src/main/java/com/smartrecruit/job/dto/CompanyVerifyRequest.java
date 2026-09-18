package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 批量核验的请求体。
 *
 * <p>{@code names} 是<b>库内公司名</b>（可以是简称，如「慧博云通」），
 * 不是工商全名 —— 锚定是核验器内部的职责，调用方不需要先知道全名。
 */
@Data
public class CompanyVerifyRequest {

    /** 要核验的公司名。上限 10 家，超限 400。 */
    private List<String> names = new ArrayList<>();

    /**
     * 是否强制重查（忽略缓存）。
     *
     * <p>默认 false —— 也就是"有缓存则 0 次调用"。
     * 只有用户明确要求"再查一次"时才置 true，因为那要再花 2 次额度。
     */
    private boolean force = false;
}

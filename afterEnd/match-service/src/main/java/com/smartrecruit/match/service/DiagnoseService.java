package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.DiagnoseResponse;
import com.smartrecruit.match.feign.dto.ResumeDTO;

/**
 * 简历诊断（T211）。
 *
 * <p>接口只有"一份简历 × 一个岗位"这一种粒度 —— 诊断是投递前自查用的单条操作，
 * 不存在"批量诊断全部岗位"的用法（那是匹配分的事，口径也不同）。
 */
public interface DiagnoseService {

    /**
     * @param resume 已由 Controller 判定过可见性的简历（非 null）
     * @param jobId  岗位 id
     * @return 覆盖率 / 命中 / 缺失 / 免责声明；岗位无技能数据时 coverage=null + reason
     */
    DiagnoseResponse diagnose(ResumeDTO resume, Long jobId);
}

package com.smartrecruit.match.mapper;

import com.smartrecruit.match.feign.dto.ResumeDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/**
 * T93 预热专用：只读取「第一份已解析简历」。
 *
 * <p>为什么不直接走 resume-service 的 Feign：预热线程里没有请求上下文，
 * {@code FeignAuthPropagationInterceptor} 取不到 token、也就不会带下去，
 * 而 job-service 的 {@code LoginRequiredAuthFilter} 对 {@code /api/**} 是「白名单为空的全登录」，
 * 匿名调用会 401 —— 所以这条路在预热线程里走不通。
 * 简历主表 {@code resume} 与 match-service 共用 {@code smart_resume} 库，直查即可，
 * 拿到的 {@code id} 交给 {@link com.smartrecruit.match.scoring.ScoringDataLoader#loadResumeProfile}
 * 后，技能的学历/工作年限仍由它从 {@code resume_skill / resume_education / resume_work_experience} 现拉，
 * 全程真实数据、零伪造。
 */
@Mapper
public interface ResumeWarmupMapper {

    /**
     * 库里第一份 parse_status=1（解析成功）的简历，按 id 升序取最早一份。
     *
     * @return 命中则非空 ResumeDTO（至少带 id）；库里没有已解析简历时返回 null
     */
    @Select("SELECT id, user_id, full_name, email, phone, summary, expected_city, expected_salary "
            + "FROM resume WHERE parse_status = 1 ORDER BY id ASC LIMIT 1")
    ResumeDTO firstParsedResume();
}

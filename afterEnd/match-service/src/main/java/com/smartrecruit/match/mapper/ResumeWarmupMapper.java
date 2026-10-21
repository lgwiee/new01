package com.smartrecruit.match.mapper;

import com.smartrecruit.match.feign.dto.ResumeDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * T95 任务1：取<b>全部</b>已解析简历做预热。
 *
 * <p>T94 只取「第一份」已解析简历，导致 demo 用户实际用的 {@code resumeId=20}
 * 在重启后的首个 {@code /recommend} 仍要走冷计算（实测 4320ms）。T95 改为取
 * <b>全部</b> {@code parse_status=1} 的简历，逐份预热（每份写两个 key：
 * {@code perSourceLimit=0} 与 {@code 20}），确保任意已解析简历的首个 recommend 都能命中缓存。
 *
 * <p>复用 T93 的分析：直查同源 {@code smart_resume} 库的 {@code resume} 表，
 * 不触发 Feign / 登录过滤（预热线程里没有请求上下文，带不下去 token）。
 * 库的简历数以后会变多，所以只取「最近创建的 5 份」(ORDER BY created_at DESC)，
 * 超出部分在 {@link com.smartrecruit.match.task.MatchWarmupListener} 里日志提示跳过，
 * 避免以后简历多了把启动拖慢。
 */
@Mapper
public interface ResumeWarmupMapper {

    /** 已解析简历总数（parse_status=1），用于日志提示跳过了多少份。 */
    @Select("SELECT COUNT(*) FROM resume WHERE parse_status = 1")
    int countParsedResumes();

    /**
     * 最近创建的至多 {@code limit} 份已解析简历（parse_status=1），按 created_at 倒序。
     *
     * @param limit 上限（T95：固定 5，超出部分由 listener 日志提示跳过）
     * @return 命中列表；库里没有已解析简历时返回空列表
     */
    @Select("SELECT id, user_id, full_name, email, phone, summary, expected_city, expected_salary "
            + "FROM resume WHERE parse_status = 1 ORDER BY created_at DESC LIMIT #{limit}")
    List<ResumeDTO> recentParsedResumes(@Param("limit") int limit);
}

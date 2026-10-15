package com.smartrecruit.resume.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 删简历时清理 {@code match_record}（T80/P1-b）。
 *
 * <p>⚠️ <b>这是一个刻意的妥协，答辩前要能讲清楚</b>：{@code match_record} 在领域上属于
 * <b>match-service</b>，本服务（resume-service）本不该直接操作它。这里之所以直连，
 * 是因为删简历需要的是<b>一个本地事务</b>：
 *
 * <ul>
 *   <li>本库里 {@code match_record.resume_id} 是 {@code RESTRICT} 外键
 *       （约束名 {@code fk_mr_resume}），不清它就删不掉 resume；</li>
 *   <li>"正确"的微服务做法是让 match-service 暴露一个内部删除接口、这边用 Feign 调 ——
 *       但那会把一次删除拆成<b>两个服务各一个事务</b>：清子表成功而删匹配记录失败时
 *       没有任何分布式事务来回滚，简历没了、匹配记录留下一堆孤儿行，
 *       反而比现在更难收场；</li>
 *   <li>本项目是<b>单库</b>部署（所有服务连同一个 {@code smart_resume}），
 *       本地事务是真实存在且有效的那个保证。</li>
 * </ul>
 *
 * <p><b>什么时候该改回去</b>：一旦 match-service <b>分库</b>（match_record 不在同一个库里），
 * 本 mapper 必须废掉，改成 Feign 调用 + 补偿/重试（例如删失败就整单失败并提示用户重试）。
 * 到那时"跨服务无事务"就是 unavoidable 的代价，而现在它只是自找的麻烦。
 *
 * <p><b>为什么不为它建 entity</b>：这里只需要一条 DELETE，建一个 {@code MatchRecord}
 * 实体会与 match-service 的那份<b>重复定义同一张表</b>——两份定义迟早会漂移，
 * 而它们之间不会有任何编译错误来提醒你。只写 SQL 就不存在这个问题。
 */
@Mapper
public interface MatchRecordCleanupMapper {

    /**
     * 按简历删除其全部匹配记录。
     *
     * @return 删除的行数（0 表示该简历没有匹配记录，属正常情况）
     */
    @Delete("DELETE FROM match_record WHERE resume_id = #{resumeId}")
    int deleteByResumeId(@Param("resumeId") Long resumeId);
}

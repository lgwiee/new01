package com.smartrecruit.job.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 站内通知表（{@code notification}）的最小写入/反查通道（T78 ④-5）。
 *
 * <p><b>为什么 job-service 会直接读写 {@code notification}</b>（这是一处必须写进报告的取舍）：
 * 投稿结果通知的"触发点"是 <b>审核动作</b>，而审核复用的是本服务的
 * {@code PUT /api/job/{jobId}/status}（工单 §0-4 明确要求"别新写审核端点"）。
 * 通知表在业务上归 match-service，从 job-service 走过去只有三条路：
 * <ol>
 *   <li><b>Feign 调 match-service</b> —— job-service 的 pom 里<b>没有</b>
 *       {@code spring-cloud-starter-loadbalancer}（只有 openfeign），
 *       加一个 {@code @FeignClient(name="match-service")} 会启动即报
 *       "No Feign Client for loadBalancing defined"，补依赖就破了本单
 *       "不引任何新依赖"的铁律；</li>
 *   <li><b>{@code raw_text} 里塞投稿人 id，由 match-service 惰性生成</b> ——
 *       {@code job} 表的 {@code SELECT *} 会把 {@code raw_text} 原样吐进
 *       {@code /api/job/list} 与 {@code /api/job/admin/list} 的响应体，
 *       等于把"谁投稿的"发给所有登录用户；而且 {@code status=0} 同时表示"待审"与"已驳回"，
 *       惰性生成分不出该发"通过"还是"驳回"；</li>
 *   <li><b>直连共享库</b> —— 本项目六个服务共用同一个库
 *       {@code smart_resume}（job-service 的 {@code application.yaml} 与 match-service
 *       的 datasource url 逐字相同，这不是本单引入的）。</li>
 * </ol>
 * 在"不引依赖 / 不改表"的双重约束下选 ③，并用本类把"越界"这一点收在<b>一个文件</b>里：
 * 语句两条、全部带注释，将来若要改回 Feign，改这一处即可。
 *
 * <p><b>写入语义与 match-service 的 {@code NotificationMapper.insertIfAbsent} 完全一致</b>
 * （{@code ON DUPLICATE KEY UPDATE id = id}）：幂等交给
 * {@code uk_notify_idem (user_id, type, biz_type, biz_id)} 唯一键，
 * 重复时影响 0 行而不是抛异常，也<b>不覆盖已有正文</b>（通知是"历史事件"快照）。
 * 刻意<b>不用</b> {@code INSERT IGNORE}：它会把外键不存在、字段超长这类真错误
 * 一并降级成警告，于是"通知静默消失"。
 */
@Mapper
public interface NotificationMapper {

    /**
     * 插入一条通知；命中唯一键则什么都不做。
     *
     * @return 1 = 本次真的新增了一条；0 = 命中重复（已存在，无需重复提醒）
     */
    @Insert("INSERT INTO notification (user_id, type, title, content, biz_type, biz_id) "
            + "VALUES (#{userId}, #{type}, #{title}, #{content}, #{bizType}, #{bizId}) "
            + "ON DUPLICATE KEY UPDATE id = id")
    int insertIfAbsent(@Param("userId") Long userId,
                       @Param("type") String type,
                       @Param("title") String title,
                       @Param("content") String content,
                       @Param("bizType") String bizType,
                       @Param("bizId") Long bizId);

    /**
     * 按 (type, biz_type, biz_id) 反查这条通知的<b>收件人</b>。
     *
     * <p>T78 的用法：审核时用 {@code type=JOB_SUBMIT_RECEIVED} + {@code biz_id=jobId}
     * 取回"这条投稿是谁提的" —— {@code job} 表没有投稿人列，
     * 这条通知行是唯一的关联存储（见 {@code NotificationType.JOB_SUBMIT_RECEIVED} 的说明）。
     *
     * <p>返回 null 表示"查不到"（例如这条岗位是采集入库的、或投稿时的通知行被清了）；
     * 调用方必须<b>容忍 null 并明确不通知</b>，绝不能编一个收件人出来。
     */
    @Select("SELECT user_id FROM notification "
            + "WHERE type = #{type} AND biz_type = #{bizType} AND biz_id = #{bizId} LIMIT 1")
    Long selectUserId(@Param("type") String type,
                      @Param("bizType") String bizType,
                      @Param("bizId") Long bizId);

    /** 某个收件人是否已收到过这一类通知（供"是否已通知过结果"的自查/幂等判断）。 */
    @Select("SELECT COUNT(*) FROM notification "
            + "WHERE user_id = #{userId} AND type = #{type} AND biz_type = #{bizType} AND biz_id = #{bizId}")
    int countExisting(@Param("userId") Long userId,
                      @Param("type") String type,
                      @Param("bizType") String bizType,
                      @Param("bizId") Long bizId);

    // ==================== T193：标注回执 / 核实结果 / 管理员待办 ====================

    /**
     * 带可选跳转链接的写入（T193）。{@link #insertIfAbsent} 原样保留：
     * 它不给 link_url 赋值，MySQL 会填 NULL，旧的 5 类通知调用点一行都不用改。
     *
     * <p>链接存的是<b>站内相对路径</b>（如 {@code /seeker/jobs?open=318}），
     * 前端用 router.push 直接走；不接受外部 URL，避免公告变成站外跳转入口。
     */
    @Insert("INSERT INTO notification (user_id, type, title, content, biz_type, biz_id, link_url) "
            + "VALUES (#{userId}, #{type}, #{title}, #{content}, #{bizType}, #{bizId}, #{linkUrl}) "
            + "ON DUPLICATE KEY UPDATE id = id")
    int insertWithLink(@Param("userId") Long userId,
                       @Param("type") String type,
                       @Param("title") String title,
                       @Param("content") String content,
                       @Param("bizType") String bizType,
                       @Param("bizId") Long bizId,
                       @Param("linkUrl") String linkUrl);

    /** 所有管理员账号 id（工单 B：待办消息发给管理员角色）。只按 role 取，不按 status 猜。 */
    @Select("SELECT id FROM sys_user WHERE role = 1")
    List<Long> selectAdminIds();

    /** 当前待核实总数（写进管理员待办通知的「有 N 条…」，N 是当时快照）。 */
    @Select("SELECT COUNT(*) FROM job_offline_report WHERE status = 0")
    long countPendingReports();
}

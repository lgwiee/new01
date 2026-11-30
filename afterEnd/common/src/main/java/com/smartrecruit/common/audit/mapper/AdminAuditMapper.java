package com.smartrecruit.common.audit.mapper;

import com.smartrecruit.common.audit.entity.AdminAuditLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 审计日志读写（T217）。
 *
 * <p>查询 SQL 刻意<b>不 select params</b>：脱敏后的参数也只落库留证，
 * 不做查询接口的返回字段，避免以后有人直接把实体序列化出去把参数带出来。
 */
@Mapper
public interface AdminAuditMapper {

    @Insert("INSERT INTO admin_audit_log"
            + "(operator_id, operator_name, action, level, target_type, target_id, "
            + " params, result, error_msg, ip) "
            + "VALUES"
            + "(#{operatorId}, #{operatorName}, #{action}, #{level}, #{targetType}, #{targetId}, "
            + " #{params}, #{result}, #{errorMsg}, #{ip})")
    int insert(AdminAuditLog record);

    @Select({"<script>",
            "SELECT id, operator_id AS operatorId, operator_name AS operatorName,",
            "       action, level, target_type AS targetType, target_id AS targetId,",
            "       result, error_msg AS errorMsg, ip, created_at AS createdAt",
            "FROM admin_audit_log WHERE 1 = 1",
            "<if test='action != null and action != \"\"'> AND action = #{action} </if>",
            "<if test='operatorId != null'> AND operator_id = #{operatorId} </if>",
            "<if test='operatorName != null and operatorName != \"\"'> AND operator_name LIKE CONCAT('%', #{operatorName}, '%') </if>",
            "<if test='targetId != null'> AND target_id = #{targetId} </if>",
            "<if test='from != null'> AND created_at &gt;= #{from} </if>",
            "<if test='to != null'> AND created_at &lt;= #{to} </if>",
            "ORDER BY id DESC LIMIT #{offset}, #{size}",
            "</script>"})
    List<AdminAuditLog> page(@Param("action") String action,
                             @Param("operatorId") Long operatorId,
                             @Param("operatorName") String operatorName,
                             @Param("targetId") Long targetId,
                             @Param("from") LocalDateTime from,
                             @Param("to") LocalDateTime to,
                             @Param("offset") long offset,
                             @Param("size") int size);

    @Select({"<script>",
            "SELECT COUNT(*) FROM admin_audit_log WHERE 1 = 1",
            "<if test='action != null and action != \"\"'> AND action = #{action} </if>",
            "<if test='operatorId != null'> AND operator_id = #{operatorId} </if>",
            "<if test='operatorName != null and operatorName != \"\"'> AND operator_name LIKE CONCAT('%', #{operatorName}, '%') </if>",
            "<if test='targetId != null'> AND target_id = #{targetId} </if>",
            "<if test='from != null'> AND created_at &gt;= #{from} </if>",
            "<if test='to != null'> AND created_at &lt;= #{to} </if>",
            "</script>"})
    long count(@Param("action") String action,
               @Param("operatorId") Long operatorId,
               @Param("operatorName") String operatorName,
               @Param("targetId") Long targetId,
               @Param("from") LocalDateTime from,
               @Param("to") LocalDateTime to);
}

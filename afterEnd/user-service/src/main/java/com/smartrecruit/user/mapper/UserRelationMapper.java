package com.smartrecruit.user.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 统计某个用户名下的业务数据量，供删除前做关联校验。
 *
 * <p>resume / match_record / user_oauth 三张表都有指向 sys_user 的外键，
 * 且都是 ON DELETE RESTRICT——带数据的用户直接删会抛数据库异常。
 * 先在这里点清数量，才能给前端一句说得明白的话（"还有 2 份简历"），
 * 而不是笼统的"删除失败"。
 *
 * <p>这三张表逻辑上分属 resume-service / match-service，但整个系统共用
 * 同一个库，这里直接读表比跨服务调用简单可靠，也少一次网络往返。
 */
@Mapper
public interface UserRelationMapper {

    @Select("SELECT COUNT(*) FROM resume WHERE user_id = #{userId}")
    int countResumes(@Param("userId") Long userId);

    @Select("SELECT COUNT(*) FROM match_record WHERE user_id = #{userId}")
    int countMatchRecords(@Param("userId") Long userId);

    @Select("SELECT COUNT(*) FROM user_oauth WHERE user_id = #{userId}")
    int countOauthBindings(@Param("userId") Long userId);
}

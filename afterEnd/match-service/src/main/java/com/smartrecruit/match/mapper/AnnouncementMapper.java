package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.entity.Announcement;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 公告档案的读写（T193 §C）。
 *
 * <p>常规 CRUD 交给 {@link BaseMapper}；这里只额外写两条"跨表"的语句：
 * 一条取用户清单（发放范围与前端下拉共用），一条数实际落库行数（对账用）。
 */
@Mapper
public interface AnnouncementMapper extends BaseMapper<Announcement> {

    /**
     * 用户清单（id / username / role）。
     *
     * <p>一次取全表、在 Java 里按范围过滤，而不是为 ALL / ROLE / USERS 各写一条动态 SQL：
     * 库里 55 个账号，全部拉回来还比一次 {@code IN (...)} 的动态拼接更好读；
     * 而且"接收人数"与"实际写进去的行数"来自同一份名单，不会出现两处口径分叉。
     */
    @Select("SELECT id AS id, username AS username, role AS role FROM sys_user ORDER BY id")
    List<Map<String, Object>> selectUserOptions();

    /** 某条公告实际展开了多少行 notification（撤回前后对账、后台列表回显）。 */
    @Select("SELECT COUNT(*) FROM notification WHERE type = 'ADMIN_ANNOUNCEMENT' AND biz_id = #{announcementId}")
    long countDelivered(@Param("announcementId") Long announcementId);
}

package com.smartrecruit.match.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 只读 {@code sys_user} 的"谁是管理员"查询（T78 ②-1）。
 *
 * <p><b>为什么不硬编码 admin 的 id</b>（工单 §B-1 明确要求）：
 * 换机器、重建演示库、删号重建之后 id 都会变（T78 实测当前是 {@code id=54}，
 * 而仓库里的 {@code smart_resume.sql} 快照里 54 号还不存在）——
 * 硬编码的结果是"反馈提交成功但没人收到"，且<b>不报错</b>。
 *
 * <p>为什么不走 Feign 问 user-service：它没有"按角色查用户"的接口，
 * 为此给 user-service 加一个端点等于扩大它的暴露面，而六个服务本来就共用同一个库
 * （本查询只读一列，且只在本服务内部用于"决定通知收件人"）。
 */
@Mapper
public interface SysUserMapper {

    /**
     * 所有可接收反馈的管理员 id（{@code role=1} 且 {@code status=1}）。
     *
     * <p>{@code status=1} 不能省：被禁用的管理员账号不该再收到新的反馈 ——
     * 否则反馈会堆在一个已经登不进去的账号里。
     */
    @Select("SELECT id FROM sys_user WHERE role = 1 AND status = 1 ORDER BY id")
    List<Long> selectAdminIds();
}

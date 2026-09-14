package com.smartrecruit.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.user.entity.UserAiConfig;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户 AI 配置 Mapper。
 *
 * <p>刻意只留 {@link BaseMapper} 的通用方法，查询条件一律用
 * {@code LambdaQueryWrapper} 写在 Java 侧，不写自定义 SQL、不用列别名。
 * 原因见 {@link UserAiConfig} 的类注释：别名与 Java 字段名不一致时
 * MyBatis 会静默映射成 null（P1 的致命 bug 就是这个根因）。
 */
@Mapper
public interface UserAiConfigMapper extends BaseMapper<UserAiConfig> {
}

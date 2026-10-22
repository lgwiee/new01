package com.smartrecruit.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.user.entity.UserAiProvider;
import org.apache.ibatis.annotations.Mapper;

/**
 * 多 Provider AI 通道 Mapper（T98）。
 *
 * <p>与 {@link UserAiConfigMapper} 一样只保留 {@link BaseMapper} 的通用方法：
 * 条件一律用 {@code LambdaQueryWrapper} 写在 Java 侧，不写自定义 SQL、不用列别名
 * （别名与 Java 字段名不一致会被 MyBatis 静默映射成 null，这是 T16/P1 的根因）。
 */
@Mapper
public interface UserAiProviderMapper extends BaseMapper<UserAiProvider> {
}

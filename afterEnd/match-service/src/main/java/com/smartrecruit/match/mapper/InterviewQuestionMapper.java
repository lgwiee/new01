package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.entity.InterviewQuestion;
import org.apache.ibatis.annotations.Mapper;

/**
 * 面试题库的数据访问（T67 §B）。
 *
 * <p>只需要 {@link BaseMapper} 提供的能力：列表用 {@code selectPage} + 条件构造器，
 * 详情用 {@code selectById}，两个查询都不涉及 join，所以这里<b>不写一行自定义 SQL</b>。
 * 条件全走 MyBatis-Plus 的 Lambda 构造器，字段名靠方法引用绑定 ——
 * 拼字符串列名的那种写法，改个字段名就要靠运行时报错才发现。
 *
 * <p>分页能生效的前提是 match-service 里注册了 {@code PaginationInnerInterceptor}
 * （见 {@code com.smartrecruit.match.config.MybatisPlusConfig}）：没有它，
 * {@code Page} 参数不会追加 LIMIT，total 恒为 0。
 */
@Mapper
public interface InterviewQuestionMapper extends BaseMapper<InterviewQuestion> {
}

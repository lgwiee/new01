package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.entity.ApplyActionLog;
import org.apache.ibatis.annotations.Mapper;

/** T221 操作留痕的数据访问（只用 BaseMapper 的 insert）。 */
@Mapper
public interface ApplyActionLogMapper extends BaseMapper<ApplyActionLog> {
}

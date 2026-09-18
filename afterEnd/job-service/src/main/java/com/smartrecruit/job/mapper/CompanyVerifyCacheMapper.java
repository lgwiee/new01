package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.job.entity.CompanyVerifyCache;
import org.apache.ibatis.annotations.Mapper;

/**
 * T29 工商主体核验缓存 Mapper。
 *
 * <p>没有自定义 SQL：全部走 MyBatis-Plus 的 {@code selectOne / insert / updateById}。
 * "同一公司只查一次"靠 {@code uk_company_name} 这个唯一索引保证，
 * 不靠应用层自觉 —— 应用层会漏，唯一索引不会。
 */
@Mapper
public interface CompanyVerifyCacheMapper extends BaseMapper<CompanyVerifyCache> {
}

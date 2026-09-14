package com.smartrecruit.job.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 分页插件。
 *
 * <p>没有这个插件时，{@code Page} 参数不会生效：SQL 不会自动追加 LIMIT，
 * 且返回对象的 total 恒为 0，前端拿不到总页数，分页与翻页全部失效。
 *
 * <p>注意：common 模块里没有任何配置类，各服务必须自己注册一份；
 * 其余服务（user / resume / match）若要分页，同样需要建这个类。
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // 指定 MySQL，让插件生成 LIMIT ?, ? 语法
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}

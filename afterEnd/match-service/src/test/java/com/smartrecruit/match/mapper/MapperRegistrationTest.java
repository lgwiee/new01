package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.smartrecruit.common.audit.config.AdminAuditConfig;
import com.smartrecruit.common.audit.mapper.AdminAuditMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

class MapperRegistrationTest {

    @Test
    void auditConfigurationRegistersExistingAndNewBusinessMappers() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(AdminAuditConfig.class);
            context.registerBean(SqlSessionFactory.class, () -> {
                Environment environment = new Environment("mapper-test", new JdbcTransactionFactory(),
                        new DriverManagerDataSource());
                return new MybatisSqlSessionFactoryBuilder().build(new MybatisConfiguration(environment));
            });
            context.refresh();

            assertThat(context.getBeansOfType(AdminAuditMapper.class)).hasSize(1);
            assertThat(context.getBeansOfType(AnnouncementMapper.class)).hasSize(1);
            assertThat(context.getBeansOfType(ApplyQueueMapper.class)).hasSize(1);
        }
    }
}

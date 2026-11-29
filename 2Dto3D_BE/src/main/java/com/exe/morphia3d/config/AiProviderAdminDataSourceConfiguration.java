package com.exe.morphia3d.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

@Configuration
public class AiProviderAdminDataSourceConfiguration {
    @Bean("aiProviderAdminJdbcTemplate")
    @ConditionalOnProperty(prefix = "ai-studio.provider-admin.datasource", name = "enabled", havingValue = "true")
    JdbcTemplate aiProviderAdminJdbcTemplate(org.springframework.core.env.Environment environment) {
        DataSource dataSource = DataSourceBuilder.create()
                .url(environment.getRequiredProperty("ai-studio.provider-admin.datasource.url"))
                .username(environment.getRequiredProperty("ai-studio.provider-admin.datasource.username"))
                .password(environment.getRequiredProperty("ai-studio.provider-admin.datasource.password"))
                .driverClassName(environment.getProperty("ai-studio.provider-admin.datasource.driver-class-name",
                        "org.postgresql.Driver"))
                .build();
        return new JdbcTemplate(dataSource);
    }

    @Bean("jdbcTemplate")
    @Primary
    @ConditionalOnProperty(prefix = "ai-studio.provider-admin.datasource", name = "enabled", havingValue = "true")
    JdbcTemplate runtimeJdbcTemplate(DataSource runtimeDataSource) {
        return new JdbcTemplate(runtimeDataSource);
    }
}

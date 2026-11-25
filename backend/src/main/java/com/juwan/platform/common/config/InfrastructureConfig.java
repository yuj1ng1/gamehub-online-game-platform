package com.juwan.platform.common.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.annotation.DbType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.util.TokenSigner;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;

/** 统一装配数据库、时钟与身份凭证使用的公共设施。 */
@Configuration
@EnableConfigurationProperties(SecurityProperties.class)
@MapperScan(
        basePackages = "com.juwan.platform",
        annotationClass = org.apache.ibatis.annotations.Mapper.class
)
public class InfrastructureConfig {

    @Bean
    Clock platformClock() {
        return Clock.systemUTC();
    }

    @Bean
    TokenSigner tokenSigner(
            ObjectMapper mapper,
            SecurityProperties properties,
            Clock clock
    ) {
        return new TokenSigner(
                mapper,
                properties.getTokenSecret(),
                clock
        );
    }

    @Bean
    BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    @Bean
    MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}

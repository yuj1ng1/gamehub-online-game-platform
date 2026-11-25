package com.juwan.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 平台后端启动入口，统一加载公共设施与各业务域的 Spring 组件。
 */
@EnableAsync
@EnableScheduling
@SpringBootApplication
public class JuwanPlatformApplication {

    /**
     * 启动平台服务。
     *
     * @param args Spring Boot 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(JuwanPlatformApplication.class, args);
    }
}

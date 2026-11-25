package com.juwan.platform.common.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/** 保存应用启动时绑定的签名、握手白名单及管理员引导配置。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app")
public class SecurityProperties {

    private String tokenSecret;
    private List<String> allowedOrigins = List.of();
    private List<String> trustedProxyAddresses = List.of();
    private String adminInitUsername;
    private String adminInitPassword;
}

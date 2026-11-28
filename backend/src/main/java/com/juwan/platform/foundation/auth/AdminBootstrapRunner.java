package com.juwan.platform.foundation.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.juwan.platform.common.config.SecurityProperties;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.mapper.SysUserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** 仅在配置了合法凭据且库内无管理员时建号，不覆盖任何已有账号。 */
@Slf4j
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private final SecurityProperties properties;
    private final SysUserMapper users;
    private final BCryptPasswordEncoder encoder;

    public AdminBootstrapRunner(
            SecurityProperties properties,
            AccountFields fields,
            SysUserMapper users,
            BCryptPasswordEncoder encoder
    ) {
        String username = properties.getAdminInitUsername();
        String password = properties.getAdminInitPassword();
        // 在管理端口启动前拒绝无效配置。第 02 册要求引导密码至少 8 字符。
        if (StringUtils.hasLength(username) || StringUtils.hasLength(password)) {
            if (!fields.isUsername(username)) {
                throw new IllegalStateException("APP_ADMIN_INIT_USERNAME 须为 4~16 位字母、数字或下划线");
            }
            if (!fields.isPassword(password, 8) || password.isBlank() || password.startsWith("CHANGE_ME_")) {
                throw new IllegalStateException("APP_ADMIN_INIT_PASSWORD 须为 8~20 字符且不超过 72 字节，并替换占位符");
            }
        }
        this.properties = properties;
        this.users = users;
        this.encoder = encoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        String username = properties.getAdminInitUsername();
        if (!StringUtils.hasLength(username)) {
            return;
        }
        if (users.exists(Wrappers.<SysUser>lambdaQuery().eq(SysUser::getRole, Role.ADMIN))) {
            return;
        }

        SysUser admin = new SysUser();
        admin.setUsername(username);
        admin.setPasswordHash(encoder.encode(properties.getAdminInitPassword()));
        admin.setNickname("平台管理员");
        admin.setAvatarCode(AccountFields.DEFAULT_AVATAR);
        admin.setRole(Role.ADMIN);
        admin.setStatus(SysUser.Status.NORMAL);
        try {
            users.insert(admin);
            log.info("默认管理员账号初始化完成");
        } catch (DuplicateKeyException exception) {
            log.warn("管理员初始化用户名已存在，保留原账号权限和密码");
        }
    }
}

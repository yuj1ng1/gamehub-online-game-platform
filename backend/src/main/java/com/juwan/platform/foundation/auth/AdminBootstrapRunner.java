package com.juwan.platform.foundation.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.juwan.platform.common.config.SecurityProperties;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/** 仅在配置了合法凭据且库内无管理员时建号，不覆盖任何已有账号。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminBootstrapRunner implements ApplicationRunner {

    private final SecurityProperties properties;
    private final AccountFields fields;
    private final SysUserMapper users;
    private final BCryptPasswordEncoder encoder;

    @Override
    public void run(ApplicationArguments args) {
        String username = properties.getAdminInitUsername();
        String password = properties.getAdminInitPassword();
        if ((username == null || username.isBlank()) && (password == null || password.isBlank())) {
            return;
        }
        if (!fields.isUsername(username) || !fields.isPassword(password, 8) || password.startsWith("CHANGE_ME_")) {
            log.warn("管理员初始化配置无效，跳过引导");
            return;
        }
        if (users.exists(Wrappers.<SysUser>lambdaQuery().eq(SysUser::getRole, Role.ADMIN))) {
            return;
        }

        SysUser admin = new SysUser();
        admin.setUsername(username);
        admin.setPasswordHash(encoder.encode(password));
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

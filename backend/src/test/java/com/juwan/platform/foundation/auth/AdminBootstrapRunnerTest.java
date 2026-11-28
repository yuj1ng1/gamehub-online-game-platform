package com.juwan.platform.foundation.auth;

import com.juwan.platform.common.config.SecurityProperties;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.mapper.SysUserMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdminBootstrapRunnerTest {

    private final SecurityProperties properties = new SecurityProperties();
    private final AccountFields fields = new AccountFields(new SensitiveWordDfaFilter(List.of()));
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);

    @ParameterizedTest
    @CsvSource({
            "test_admin, short, APP_ADMIN_INIT_PASSWORD",
            "test_admin, test123, APP_ADMIN_INIT_PASSWORD",
            "test_admin, 0123456789abcdefghijk, APP_ADMIN_INIT_PASSWORD",
            "test_admin, CHANGE_ME_INIT, APP_ADMIN_INIT_PASSWORD",
            "test_admin, , APP_ADMIN_INIT_PASSWORD",
            ", test-password, APP_ADMIN_INIT_USERNAME",
            "test-admin, test-password, APP_ADMIN_INIT_USERNAME"
    })
    void 无效配置在引导执行前阻断应用启动(String username, String password, String property) {
        properties.setAdminInitUsername(username);
        properties.setAdminInitPassword(password);

        assertThatIllegalStateException().isThrownBy(this::bootstrap).satisfies(error -> {
            assertThat(error).hasMessageContaining(property);
            if (password != null) {
                assertThat(error.getMessage()).doesNotContain(password);
            }
        });
        verifyNoInteractions(users);
    }

    @Test
    void 未配置凭据时跳过引导() {
        properties.setAdminInitUsername("");
        properties.setAdminInitPassword("");

        bootstrap().run(new DefaultApplicationArguments());

        verifyNoInteractions(users);
    }

    @Test
    void 合法配置创建使用BCrypt哈希的正常管理员() {
        properties.setAdminInitUsername("test_admin");
        properties.setAdminInitPassword("test-password");
        when(users.exists(any())).thenReturn(false);

        bootstrap().run(new DefaultApplicationArguments());

        ArgumentCaptor<SysUser> account = ArgumentCaptor.forClass(SysUser.class);
        verify(users).insert(account.capture());
        SysUser admin = account.getValue();
        assertThat(admin.getUsername()).isEqualTo("test_admin");
        assertThat(admin.getRole()).isEqualTo(Role.ADMIN);
        assertThat(admin.getStatus()).isEqualTo(SysUser.Status.NORMAL);
        assertThat(admin.getPasswordHash()).isNotEqualTo(properties.getAdminInitPassword());
        assertThat(encoder.matches(properties.getAdminInitPassword(), admin.getPasswordHash())).isTrue();
    }

    private AdminBootstrapRunner bootstrap() {
        return new AdminBootstrapRunner(
                properties,
                fields,
                users,
                encoder
        );
    }
}

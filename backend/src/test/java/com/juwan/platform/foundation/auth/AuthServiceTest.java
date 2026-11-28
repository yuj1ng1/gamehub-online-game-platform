package com.juwan.platform.foundation.auth;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.TokenSigner;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.AuthService.Ban;
import com.juwan.platform.foundation.auth.AuthService.LoginInput;
import com.juwan.platform.foundation.auth.mapper.SysUserMapper;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.session.SessionRegistry;
import com.juwan.platform.foundation.session.SessionService;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthServiceTest {

    private static final String LOGIN_IP = "127.0.0.1";
    private static final LoginInput INPUT = new LoginInput("player_01", "test-pass");

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-25T08:00:00Z"), ZoneOffset.UTC);
    private final LocalDateTime now = ClockUtil.toBusinessTime(clock.instant());
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final ObjectMapper json = new ObjectMapper();
    private final RoomService rooms = mock(RoomService.class);
    private final SessionRegistry sessions = new SessionRegistry(clock, 200);
    private final TokenSigner signer = new TokenSigner(
            json,
            "test-only-token-secret-not-for-deployment",
            clock
    );
    private final AuthService auth = new AuthService(
            clock,
            new AccountFields(new SensitiveWordDfaFilter(List.of())),
            encoder,
            users,
            signer,
            sessions,
            new SessionService(
                    sessions,
                    rooms,
                    mock(WsOutboundRouter.class),
                    clock
            ),
            rooms,
            new RateLimiterRegistry(clock)
    );

    @BeforeAll
    static void registerMapperMetadata() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), "auth-test"),
                SysUser.class
        );
    }

    @Test
    void 封禁期登录返回2003及原因与解封时间() {
        SysUser banned = bannedUntil(now.plusHours(1));
        when(users.selectOne(any())).thenReturn(banned);
        when(users.selectById(1L)).thenReturn(banned);

        assertThatExceptionOfType(BizException.class)
                .isThrownBy(() -> auth.login(INPUT, LOGIN_IP))
                .satisfies(error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_BANNED);
                    assertThat(error.getData()).isEqualTo(new Ban("测试封禁", banned.getBanUntil()));
                });
        verify(users, never()).update(any());
        assertThat(sessions.size()).isZero();
    }

    @Test
    void 封禁截止时使用原状态和截止时间条件自动恢复后签发凭证() {
        SysUser expired = bannedUntil(now);
        when(users.selectOne(any())).thenReturn(expired);
        when(users.selectById(1L)).thenReturn(expired);
        when(users.update(any())).thenReturn(1);

        AuthService.Login login = auth.login(INPUT, LOGIN_IP);

        ArgumentCaptor<Wrapper<SysUser>> updates = ArgumentCaptor.captor();
        verify(users, times(2)).update(updates.capture());
        LambdaUpdateWrapper<?> cas = (LambdaUpdateWrapper<?>) updates.getAllValues().getFirst();
        assertThat(cas.getSqlSegment()).contains("id =", "status =", "ban_until =");
        assertThat(cas.getSqlSet()).contains("status=", "ban_until=", "ban_reason=");
        assertThat(cas.getParamNameValuePairs().values())
                .contains(1L, SysUser.Status.BANNED, now, SysUser.Status.NORMAL, null);
        assertThat(expired.getStatus()).isEqualTo(SysUser.Status.NORMAL);
        assertThat(expired.getBanReason()).isNull();
        assertThat(expired.getBanUntil()).isNull();
        assertThat(signer.verify(login.accessToken()).aid()).isEqualTo("U_1");
        assertThat(sessions.size()).isEqualTo(1);
    }

    @Test
    void 自动解封条件更新失败时保留并发写入的新封禁() {
        SysUser expired = bannedUntil(now);
        SysUser renewed = bannedUntil(now.plusHours(2));
        when(users.selectOne(any())).thenReturn(expired);
        when(users.update(any())).thenReturn(0);
        when(users.selectById(1L)).thenReturn(expired, renewed);

        assertThatExceptionOfType(BizException.class)
                .isThrownBy(() -> auth.login(INPUT, LOGIN_IP))
                .satisfies(error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_BANNED);
                    assertThat(error.getData()).isEqualTo(new Ban("测试封禁", renewed.getBanUntil()));
                });
        assertThat(sessions.size()).isZero();
    }

    @Test
    void 已登录账号命中封禁后撤销旧凭证且解封不恢复旧代次() {
        SysUser user = player();
        when(users.selectOne(any())).thenReturn(user);
        when(users.selectById(1L)).thenReturn(user);
        AuthService.Login login = auth.login(INPUT, LOGIN_IP);
        when(users.selectById(1L)).thenReturn(bannedUntil(now.plusHours(1)), user);

        assertThatExceptionOfType(BizException.class)
                .isThrownBy(() -> auth.authenticate(login.accessToken()))
                .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_BANNED));
        assertThatExceptionOfType(BizException.class)
                .isThrownBy(() -> auth.authenticateHandshake(login.accessToken()))
                .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        assertThat(sessions.size()).isZero();
    }

    private SysUser bannedUntil(LocalDateTime until) {
        SysUser player = player();
        player.setStatus(SysUser.Status.BANNED);
        player.setBanReason("测试封禁");
        player.setBanUntil(until);
        return player;
    }

    private SysUser player() {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername(INPUT.username());
        user.setPasswordHash(encoder.encode(INPUT.password()));
        user.setRole(Role.USER);
        user.setNickname("测试玩家");
        user.setAvatarCode("avatar_01");
        user.setStatus(SysUser.Status.NORMAL);
        return user;
    }
}

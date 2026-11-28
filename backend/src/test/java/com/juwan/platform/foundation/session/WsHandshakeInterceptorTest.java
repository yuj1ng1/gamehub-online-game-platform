package com.juwan.platform.foundation.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.config.SecurityProperties;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import com.juwan.platform.common.util.TokenSigner;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.AccountFields;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.auth.AuthService;
import com.juwan.platform.foundation.auth.AuthService.GuestInput;
import com.juwan.platform.foundation.auth.AuthService.Login;
import com.juwan.platform.foundation.auth.mapper.SysUserMapper;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import com.juwan.platform.foundation.ws.WsOutboundRouter.Connection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.socket.WebSocketHandler;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WsHandshakeInterceptorTest {

    private static final String ORIGIN = "http://localhost:5173";
    private final Clock clock = mock(Clock.class);
    private Instant now = Instant.parse("2026-11-25T08:00:00Z");
    private final ObjectMapper json = new ObjectMapper();
    private final RoomService rooms = mock(RoomService.class);
    private final SessionRegistry sessions = new SessionRegistry(clock, 200);
    private final SessionService lifecycle = new SessionService(
            sessions,
            rooms,
            mock(WsOutboundRouter.class),
            clock
    );
    private final AuthService auth = new AuthService(
            clock,
            new AccountFields(new SensitiveWordDfaFilter(List.of())),
            mock(BCryptPasswordEncoder.class),
            mock(SysUserMapper.class),
            new TokenSigner(
                    json,
                    "test-only-handshake-secret-not-for-deployment",
                    clock
            ),
            sessions,
            lifecycle,
            rooms,
            new RateLimiterRegistry(clock)
    );
    private final SecurityProperties properties = new SecurityProperties();
    private final WsHandshakeInterceptor handshake = new WsHandshakeInterceptor(
            properties,
            auth,
            json
    );

    @BeforeEach
    void configureClockAndOrigin() {
        when(clock.instant()).thenAnswer(call -> now);
        when(clock.millis()).thenAnswer(call -> now.toEpochMilli());
        properties.setAllowedOrigins(List.of(ORIGIN));
    }

    @Test
    void 大厅断线超过十五秒只回收名额且原凭证可重新握手() throws IOException {
        Login login = disconnectGuest();
        now = now.plusSeconds(16);
        lifecycle.sweep();

        assertThat(sessions.size()).isZero();
        assertThat(auth.authenticate(login.accessToken()).actorId()).isEqualTo(login.actorId());
        Handshake accepted = offer(login.accessToken());
        assertThat(accepted.accepted()).isTrue();
        assertThat(accepted.actor().actorId()).isEqualTo(login.actorId());
        assertThat(accepted.actor().expiresAt()).isEqualTo(login.expiresAt());

        lifecycle.connect(accepted.actor(), socket("ws-resumed"));
        assertThat(sessions.size()).isEqualTo(1);
    }

    @Test
    void 已释放名额的凭证满额握手返回503和3002而已占位凭证可握手() throws IOException {
        Login login = disconnectGuest();
        now = now.plusSeconds(16);
        lifecycle.sweep();
        Login reserved = guest();
        ActorPrincipal last = null;
        for (int i = 1; i < 200; i++) {
            last = registeredGuest(i);
        }
        assertThat(sessions.size()).isEqualTo(200);

        Handshake rejected = offer(login.accessToken());
        assertThat(rejected.accepted()).isFalse();
        assertThat(rejected.actor()).isNull();
        assertThat(rejected.response().getStatus()).isEqualTo(503);
        assertThat(json.readTree(rejected.response().getContentAsByteArray()).path("code").asInt()).isEqualTo(3002);
        ActorPrincipal offline = auth.authenticate(login.accessToken());
        assertThatExceptionOfType(BizException.class)
                .isThrownBy(() -> sessions.withRoomAdmission(offline, entry -> null))
                .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.SESSION_CAPACITY_FULL));

        assertThat(offer(reserved.accessToken()).accepted()).isTrue();
        lifecycle.logout(last);
        assertThat(offer(login.accessToken()).accepted()).isTrue();
        assertThat(sessions.size()).isEqualTo(200);
    }

    @Test
    void 首连预留超时后仍可认证且登出后原凭证不能重新握手() throws IOException {
        Login login = guest();
        now = now.plusSeconds(31);
        lifecycle.sweep();

        assertThat(sessions.size()).isZero();
        ActorPrincipal offline = auth.authenticate(login.accessToken());
        lifecycle.logout(offline);
        Handshake rejected = offer(login.accessToken());
        assertThat(rejected.accepted()).isFalse();
        assertThat(rejected.response().getStatus()).isEqualTo(401);
        assertThat(json.readTree(rejected.response().getContentAsByteArray()).path("code").asInt()).isEqualTo(2001);
        assertThat(sessions.size()).isZero();
    }

    @Test
    void 凭证满二十四小时立即拒绝握手且巡检清除离线代次() throws IOException {
        Login login = disconnectGuest();
        now = now.plusSeconds(16);
        lifecycle.sweep();
        ActorPrincipal offline = auth.authenticate(login.accessToken());

        now = Instant.ofEpochMilli(login.expiresAt()).minus(Duration.ofMillis(1));
        assertThat(auth.authenticate(login.accessToken())).isEqualTo(offline);
        now = now.plusMillis(1);
        Handshake rejected = offer(login.accessToken());
        assertThat(rejected.accepted()).isFalse();
        assertThat(rejected.response().getStatus()).isEqualTo(401);
        lifecycle.sweep();
        assertThat(sessions.entries()).isEmpty();
    }

    private Login disconnectGuest() {
        Login login = guest();
        ActorPrincipal actor = auth.authenticate(login.accessToken());
        Connection first = socket("ws-first");
        lifecycle.connect(actor, first);
        lifecycle.closed(actor, first);
        return login;
    }

    private Login guest() {
        return auth.guest(new GuestInput("测试访客", "avatar_01"), "127.0.0.1");
    }

    private ActorPrincipal registeredGuest(int number) {
        ActorPrincipal actor = new ActorPrincipal(
                "G_%012d".formatted(number),
                null,
                Role.GUEST,
                "tk_" + number,
                now.plus(Duration.ofHours(24)).toEpochMilli(),
                "占位访客",
                "avatar_01",
                null
        );
        lifecycle.openGuest(actor);
        return actor;
    }

    private Connection socket(String id) {
        Connection connection = mock(Connection.class);
        when(connection.id()).thenReturn(id);
        return connection;
    }

    private Handshake offer(String token) throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws");
        request.addHeader(HttpHeaders.ORIGIN, ORIGIN);
        request.setQueryString("token=" + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();
        boolean accepted = handshake.beforeHandshake(
                new ServletServerHttpRequest(request),
                new ServletServerHttpResponse(response),
                mock(WebSocketHandler.class),
                attributes
        );
        return new Handshake(
                accepted,
                (ActorPrincipal) attributes.get(WsHandshakeInterceptor.ACTOR),
                response
        );
    }

    private record Handshake(boolean accepted, ActorPrincipal actor, MockHttpServletResponse response) {
    }
}

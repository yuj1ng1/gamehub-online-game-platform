package com.juwan.platform.foundation.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.config.SecurityProperties;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.foundation.auth.AuthService;
import com.juwan.platform.foundation.session.WsHandshakeInterceptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.WebSocketHandler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class ProtocolContractTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void 检查实时信封的字段类型和请求关联() throws IOException {
        var inbound = WsEnvelope.Inbound.read(json.readTree("""
                {"v":1,"type":"PING","reqId":"c_31","ts":1234,"data":{}}
                """));
        var pong = json.valueToTree(WsEnvelope.event(
                "PONG",
                inbound.reqId(),
                null,
                null,
                1235,
                Map.of("serverTs", 1235)
        ));
        assertThat(pong.fieldNames()).toIterable().containsExactlyInAnyOrder(
                "v", "type", "reqId", "roomCode", "seq", "serverTs", "code", "msg", "data"
        );
        assertThat(pong.path("reqId").asText()).isEqualTo("c_31");
        assertThat(pong.path("roomCode").isNull()).isTrue();
        assertThat(pong.path("serverTs").asLong()).isEqualTo(pong.path("data").path("serverTs").asLong());

        assertThatExceptionOfType(BizException.class).isThrownBy(() -> WsEnvelope.Inbound.read(json.readTree("""
                {"v":"1","type":"PING","reqId":"c_31","ts":1234,"data":{}}
                """)));
    }

    @Test
    void 握手校验精确Origin且错误日志固定掩码(CapturedOutput output) throws IOException {
        SecurityProperties properties = new SecurityProperties();
        properties.setAllowedOrigins(List.of("https://game.example.com"));
        AuthService auth = mock(AuthService.class);
        WsHandshakeInterceptor handshake = new WsHandshakeInterceptor(
                properties,
                auth,
                json
        );
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws");
        request.setQueryString("token=fixture-not-a-real-token");
        request.addHeader("Origin", "https://untrusted.example.com");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(handshake.beforeHandshake(
                new ServletServerHttpRequest(request),
                new ServletServerHttpResponse(response),
                mock(WebSocketHandler.class),
                new HashMap<>()
        )).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        verifyNoInteractions(auth);

        request.removeHeader("Origin");
        request.addHeader("Origin", "https://game.example.com");
        response = new MockHttpServletResponse();
        when(auth.authenticateHandshake("fixture-not-a-real-token"))
                .thenThrow(new BizException(ErrorCode.SESSION_KICKED));

        assertThat(handshake.beforeHandshake(
                new ServletServerHttpRequest(request),
                new ServletServerHttpResponse(response),
                mock(WebSocketHandler.class),
                new HashMap<>()
        )).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(json.readTree(response.getContentAsByteArray()).path("code").asInt()).isEqualTo(2002);
        assertThat(output.getOut()).contains("token=***").doesNotContain("fixture-not-a-real-token");
    }

    @Test
    void 游戏包不能引入WebSocket或数据库Mapper() throws IOException {
        Path source = Path.of("src/main/java/com/juwan/platform/game");
        if (!Files.isDirectory(source)) {
            // 阶段 2 还没有生产引擎，后续新增该包时此门禁自动扫描。
            return;
        }

        Pattern forbidden = Pattern.compile(
                "(?m)^\\s*import\\s+(?:static\\s+)?(?:org\\.springframework\\.web\\.socket\\.|[^;\\n]*\\.mapper\\.)"
        );
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                assertThat(forbidden.matcher(Files.readString(file)).find())
                        .as("引擎依赖边界 %s", file)
                        .isFalse();
            }
        }
    }
}

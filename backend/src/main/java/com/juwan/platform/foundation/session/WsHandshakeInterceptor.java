package com.juwan.platform.foundation.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.config.SecurityProperties;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.auth.AuthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.io.IOException;
import java.util.Map;

/** 在升级前校验 Origin、登录代次及封禁状态并预留名额，拒绝日志不记录请求 URL。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WsHandshakeInterceptor implements HandshakeInterceptor {

    public static final String ACTOR = WsHandshakeInterceptor.class.getName() + ".actor";

    private final SecurityProperties properties;
    private final AuthService auth;
    private final ObjectMapper json;

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler handler,
            Map<String, Object> attributes
    ) throws IOException {
        String origin = request.getHeaders().getOrigin();
        if (origin == null || !properties.getAllowedOrigins().contains(origin)) {
            return reject(response, new BizException(ErrorCode.FORBIDDEN_ROLE, "连接来源未获授权"));
        }

        try {
            ActorPrincipal principal = auth.authenticateHandshake(token(request));
            attributes.put(ACTOR, principal);
            return true;
        } catch (BizException exception) {
            return reject(response, exception);
        }
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler handler,
            Exception exception
    ) {
        if (exception != null) {
            log.warn("WebSocket 握手失败，token=***，异常类型={}", exception.getClass().getName());
        }
    }

    private String token(ServerHttpRequest request) {
        String query = request.getURI().getRawQuery();
        if (query == null || !query.startsWith("token=") || query.indexOf('&') >= 0) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return query.substring("token=".length());
    }

    private boolean reject(ServerHttpResponse response, BizException exception) throws IOException {
        ErrorCode error = exception.getErrorCode();
        log.info("拒绝 WebSocket 握手，token=***，业务码={}", error.code());
        response.setStatusCode(error.httpStatus());
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        json.writeValue(response.getBody(), ApiResponse.of(
                error.code(),
                exception.getMessage(),
                exception.getData()
        ));
        return false;
    }
}

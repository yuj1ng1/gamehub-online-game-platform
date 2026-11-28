package com.juwan.platform.foundation.ws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.session.SessionService;
import com.juwan.platform.foundation.session.WsHandshakeInterceptor;
import com.juwan.platform.foundation.ws.WsEnvelope.Inbound;
import com.juwan.platform.foundation.ws.WsOutboundRouter.Connection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.time.Clock;
import java.util.Map;

/** 统一文本 WS 端点，握手之外的绑定与指令仍按身份代次校验。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PlatformWebSocketHandler extends TextWebSocketHandler {

    private static final String PEER = PlatformWebSocketHandler.class.getName() + ".peer";

    private final Clock clock;
    private final ObjectMapper json;
    private final WsOutboundRouter outbound;
    private final SessionService sessions;
    private final RoomService rooms;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Connection connection = outbound.wrap(session);
        session.getAttributes().put(PEER, connection);

        try {
            ActorPrincipal principal = actor(session);
            if (principal == null) {
                throw new BizException(ErrorCode.UNAUTHORIZED);
            }
            sessions.connect(principal, connection);
        } catch (BizException exception) {
            reject(
                    connection,
                    null,
                    exception
            );
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        long receivedNanos = System.nanoTime();
        Connection connection = connection(session);
        if (connection == null) {
            return;
        }
        if (message.getPayloadLength() > WsOutboundRouter.MAX_INBOUND_BYTES) {
            connection.close(CloseStatus.TOO_BIG_TO_PROCESS);
            return;
        }

        String reqId = null;
        try {
            JsonNode frame = json.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(message.getPayload());
            reqId = WsEnvelope.readRequestId(frame);
            Inbound inbound = Inbound.read(frame);

            ActorPrincipal principal = actor(session);
            if (principal == null) {
                throw new BizException(ErrorCode.UNAUTHORIZED);
            }
            boolean measure = inbound.type().equals("CHAT_SEND") || inbound.type().equals("GAME_CMD");
            if (measure) {
                outbound.beginDispatch(receivedNanos);
            }
            try {
                sessions.onMessage(
                        principal,
                        connection,
                        entry -> {
                            if (inbound.type().equals("PING")) {
                                pong(connection, inbound.reqId());
                                return;
                            }
                            rooms.command(entry, inbound);
                        }
                );
            } finally {
                if (measure) {
                    outbound.endDispatch();
                }
            }
        } catch (JsonProcessingException exception) {
            reject(
                    connection,
                    null,
                    new BizException(ErrorCode.PARAM_INVALID, "WebSocket 消息须为合法 JSON")
            );
        } catch (BizException exception) {
            reject(
                    connection,
                    reqId,
                    exception
            );
        } catch (RuntimeException exception) {
            log.error("WS 指令处理失败，异常类型={}", exception.getClass().getName());
            connection.close(CloseStatus.SERVER_ERROR);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("WebSocket 传输结束，异常类型={}", exception.getClass().getName());
        Connection connection = connection(session);
        if (connection != null) {
            connection.close(CloseStatus.SERVER_ERROR);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        ActorPrincipal principal = actor(session);
        Connection connection = connection(session);
        if (principal != null && connection != null) {
            sessions.closed(principal, connection);
        }
    }

    private void pong(Connection connection, String reqId) {
        long now = clock.millis();
        outbound.send(connection, WsEnvelope.event(
                "PONG",
                reqId,
                null,
                null,
                now,
                Map.of("serverTs", now)
        ));
    }

    private void reject(
            Connection connection,
            String reqId,
            BizException exception
    ) {
        outbound.send(connection, WsEnvelope.error(
                reqId,
                clock.millis(),
                exception
        ));
        switch (exception.getErrorCode()) {
            case SESSION_KICKED -> connection.close(WsOutboundRouter.SESSION_KICKED);
            case ACCOUNT_BANNED -> connection.close(WsOutboundRouter.ACCOUNT_BANNED);
            case UNAUTHORIZED -> connection.close(CloseStatus.POLICY_VIOLATION);
            case SESSION_CAPACITY_FULL -> connection.close(CloseStatus.SERVICE_OVERLOAD);
            default -> {
                // 业务错误只返回回执，连接仍可继续处理其余指令。
            }
        }
    }

    private ActorPrincipal actor(WebSocketSession session) {
        return (ActorPrincipal) session.getAttributes().get(WsHandshakeInterceptor.ACTOR);
    }

    private Connection connection(WebSocketSession session) {
        return (Connection) session.getAttributes().get(PEER);
    }
}

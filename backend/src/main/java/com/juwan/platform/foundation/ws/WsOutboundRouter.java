package com.juwan.platform.foundation.ws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** 将房间锁内入队与实际网络写入分离，单连接按入队顺序发送。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WsOutboundRouter {

    public static final int MAX_INBOUND_BYTES = 64 * 1024;
    public static final CloseStatus SESSION_KICKED = new CloseStatus(4001, "SESSION_KICKED");
    public static final CloseStatus ACCOUNT_BANNED = new CloseStatus(4003, "ACCOUNT_BANNED");
    private static final int SEND_TIMEOUT_MS = 5000;
    private static final int OUTBOX_LIMIT = 256 * 1024;
    private static final CloseStatus SLOW_CONNECTION = new CloseStatus(1013, "OUTBOX_FULL");

    private final ObjectMapper mapper;
    private final ExecutorService writers = Executors.newVirtualThreadPerTaskExecutor();

    public Connection wrap(WebSocketSession socket) {
        if (socket instanceof NativeWebSocketSession nativeSocket) {
            var tomcatSession = nativeSocket.getNativeSession(jakarta.websocket.Session.class);
            if (tomcatSession != null) {
                // 单写者不会触发装饰器的并发发送检测，底层阻塞写也需要独立限时。
                tomcatSession.getUserProperties().put(
                        "org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT",
                        (long) SEND_TIMEOUT_MS
                );
            }
        }

        socket.setTextMessageSizeLimit(MAX_INBOUND_BYTES);
        return new Connection(new ConcurrentWebSocketSessionDecorator(
                socket,
                SEND_TIMEOUT_MS,
                OUTBOX_LIMIT
        ));
    }

    public void send(Connection target, WsEnvelope envelope) {
        if (target == null) {
            return;
        }
        try {
            target.offer(new TextMessage(mapper.writeValueAsBytes(envelope)));
        } catch (JsonProcessingException exception) {
            log.error(
                    "实时消息序列化失败，事件={}，异常类型={}",
                    envelope.type(),
                    exception.getClass().getName()
            );
            target.close(CloseStatus.SERVER_ERROR);
        }
    }

    @PreDestroy
    void stop() {
        writers.shutdown();
    }

    /** 单连接有界出站队列，只有写线程执行 WebSocket 网络 I/O。 */
    public final class Connection {

        private final ConcurrentWebSocketSessionDecorator socket;
        private final Deque<TextMessage> pending = new ArrayDeque<>();
        private int pendingBytes;
        private boolean draining;
        private CloseStatus closeStatus;

        private Connection(ConcurrentWebSocketSessionDecorator socket) {
            this.socket = socket;
        }

        public String id() {
            return socket.getId();
        }

        public boolean isOpen() {
            return socket.isOpen();
        }

        private synchronized void offer(TextMessage message) {
            if (closeStatus != null || writers.isShutdown()) {
                return;
            }

            if (pendingBytes + message.getPayloadLength() > OUTBOX_LIMIT) {
                pending.clear();
                pendingBytes = 0;
                closeStatus = SLOW_CONNECTION;
            } else {
                pending.addLast(message);
                pendingBytes += message.getPayloadLength();
            }
            startDrain();
        }

        public synchronized void close(CloseStatus status) {
            if (closeStatus == null) {
                closeStatus = status;
            }
            startDrain();
        }

        private void startDrain() {
            if (!draining && !writers.isShutdown()) {
                draining = true;
                try {
                    writers.execute(this::drain);
                } catch (RejectedExecutionException exception) {
                    // 应用停止期间由容器关闭连接，队列无需继续持有消息。
                    pending.clear();
                    pendingBytes = 0;
                    draining = false;
                }
            }
        }

        private void drain() {
            while (true) {
                TextMessage message;
                CloseStatus ending;
                synchronized (this) {
                    message = pending.pollFirst();
                    ending = closeStatus;
                    if (message != null) {
                        pendingBytes -= message.getPayloadLength();
                    } else if (ending == null) {
                        draining = false;
                        return;
                    }
                }

                try {
                    if (message != null && socket.isOpen()) {
                        socket.sendMessage(message);
                        continue;
                    }
                    if (socket.isOpen() && ending != null) {
                        socket.close(ending);
                    }
                    return;
                } catch (IOException | IllegalStateException exception) {
                    forceCloseAfterWriteFailure(exception);
                    return;
                }
            }
        }

        private void forceCloseAfterWriteFailure(Exception failure) {
            synchronized (this) {
                pending.clear();
                pendingBytes = 0;
                closeStatus = CloseStatus.SERVER_ERROR;
            }

            log.debug("实时连接写入结束，异常类型={}", failure.getClass().getName());
            try {
                socket.close(CloseStatus.SERVER_ERROR);
            } catch (IOException | IllegalStateException exception) {
                log.debug("实时连接关闭结束，异常类型={}", exception.getClass().getName());
            }
        }
    }
}

package com.juwan.platform.foundation.ws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** 将房间锁内入队与实际网络写入分离，单连接按入队顺序发送。 */
@Slf4j
@Component
public class WsOutboundRouter {

    public static final int MAX_INBOUND_BYTES = 64 * 1024;
    public static final CloseStatus SESSION_KICKED = new CloseStatus(4001, "SESSION_KICKED");
    public static final CloseStatus ACCOUNT_BANNED = new CloseStatus(4003, "ACCOUNT_BANNED");
    private static final int SEND_TIMEOUT_MS = 5000;
    private static final int OUTBOX_LIMIT = 256 * 1024;
    private static final CloseStatus SLOW_CONNECTION = new CloseStatus(1013, "OUTBOX_FULL");

    private final ObjectMapper mapper;
    private final ExecutorService writers = Executors.newVirtualThreadPerTaskExecutor();
    private final Timer dispatchTimer;
    private final ThreadLocal<DispatchTiming> dispatchTiming = new ThreadLocal<>();

    public WsOutboundRouter(ObjectMapper mapper, MeterRegistry meters) {
        this.mapper = mapper;
        int[] boundariesMs = {1, 2, 4, 8, 12, 16, 20, 30, 50, 100, 200, 500, 1000, 3000};
        dispatchTimer = Timer.builder("juwan.ws.receive.to.enqueue")
                .description("从收到 WS 指令到它的最后一条实时消息进入出站队列")
                .serviceLevelObjectives(Arrays.stream(boundariesMs).mapToObj(Duration::ofMillis)
                        .toArray(Duration[]::new))
                .register(meters);
    }

    void beginDispatch(long receivedNanos) {
        dispatchTiming.set(new DispatchTiming(receivedNanos));
    }

    void endDispatch() {
        DispatchTiming timing = dispatchTiming.get();
        dispatchTiming.remove();
        if (timing != null && timing.enqueued) {
            dispatchTimer.record(timing.lastEnqueueNanos - timing.receivedNanos, TimeUnit.NANOSECONDS);
        }
    }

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
            boolean accepted = target.offer(new TextMessage(mapper.writeValueAsBytes(envelope)));
            if (accepted && ("CHAT_MESSAGE".equals(envelope.type()) || "GAME_EVENT".equals(envelope.type()))) {
                DispatchTiming timing = dispatchTiming.get();
                if (timing != null) {
                    // 同一指令可能向多人入队。取最后一次成功入队，定时广播则不在此调用栈内。
                    timing.lastEnqueueNanos = System.nanoTime();
                    timing.enqueued = true;
                }
            }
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

    private static final class DispatchTiming {

        private final long receivedNanos;
        private long lastEnqueueNanos;
        private boolean enqueued;

        private DispatchTiming(long receivedNanos) {
            this.receivedNanos = receivedNanos;
        }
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

        private synchronized boolean offer(TextMessage message) {
            if (closeStatus != null || writers.isShutdown()) {
                return false;
            }

            if (pendingBytes + message.getPayloadLength() > OUTBOX_LIMIT) {
                pending.clear();
                pendingBytes = 0;
                closeStatus = SLOW_CONNECTION;
                startDrain();
                return false;
            }
            pending.addLast(message);
            pendingBytes += message.getPayloadLength();
            startDrain();
            return true;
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

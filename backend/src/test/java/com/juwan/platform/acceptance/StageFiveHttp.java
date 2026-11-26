package com.juwan.platform.acceptance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

/** 真服务的 REST、实际握手和 WS 帧收集夹具。 */
final class StageFiveHttp {

    static final String PASSWORD = "fixture-only-pass";
    private static final AtomicInteger IP_COUNTER = new AtomicInteger(1);
    private static final HttpClient SOCKETS = HttpClient.newHttpClient();

    private final TestRestTemplate http;
    private final ObjectMapper json;
    private final int port;

    StageFiveHttp(
            TestRestTemplate http,
            ObjectMapper json,
            int port
    ) {
        this.http = http;
        this.json = json;
        this.port = port;
    }

    Actor login(long id, String username) {
        return new Actor(id, username, data(loginResponse(username)).path("accessToken").asText());
    }

    ResponseEntity<JsonNode> loginResponse(String username) {
        return exchange(
                POST,
                "/auth/login",
                null,
                Map.of("username", username, "password", PASSWORD)
        );
    }

    Actor guest(String nickname) {
        JsonNode login = data(exchange(
                POST,
                "/auth/guest",
                null,
                Map.of("nickname", nickname, "avatarCode", "avatar_02")
        ));
        return new Actor(0, "", login.path("accessToken").asText());
    }

    private ResponseEntity<JsonNode> exchange(
            HttpMethod method,
            String path,
            String token,
            Object body
    ) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        headers.set("X-Real-IP", "127.0.1." + (1 + IP_COUNTER.getAndIncrement() % 250));
        return http.exchange(
                "/api" + path,
                method,
                new HttpEntity<>(body, headers),
                JsonNode.class
        );
    }

    static int code(ResponseEntity<JsonNode> response) {
        return response.getBody().path("code").intValue();
    }

    static JsonNode data(ResponseEntity<JsonNode> response) {
        expect(
                response,
                200,
                0
        );
        return response.getBody().path("data");
    }

    static void expect(
            ResponseEntity<JsonNode> response,
            int status,
            int businessCode
    ) {
        assertThat(response.getStatusCode().value())
                .as("HTTP 状态与业务码 %s", code(response))
                .isEqualTo(status);
        assertThat(code(response)).isEqualTo(businessCode);
    }

    final class Actor {

        final long id;
        final String username;
        private final String token;

        Actor(
                long id,
                String username,
                String token
        ) {
            this.id = id;
            this.username = username;
            this.token = token;
        }

        ResponseEntity<JsonNode> get(String path) {
            return send(
                    GET,
                    path,
                    null
            );
        }

        ResponseEntity<JsonNode> send(
                HttpMethod method,
                String path,
                Object body
        ) {
            return exchange(
                    method,
                    path,
                    token,
                    body
            );
        }

        ResponseEntity<JsonNode> create(
                String game,
                int players,
                boolean privateRoom
        ) {
            return send(
                    POST,
                    "/rooms",
                    Map.of(
                            "gameCode", game,
                            "roomName", "阶段五验收房",
                            "maxPlayers", players,
                            "allowSpectate", true,
                            "isPrivate", privateRoom,
                            "roomPassword", "112233"
                    )
            );
        }

        Probe socket() {
            Probe listener = new Probe();
            listener.socket = SOCKETS.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(4))
                    .header("Origin", "http://127.0.0.1:5173")
                    .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?token=" + token), listener)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .join();
            listener.send("PING", Map.of());
            listener.frame("PONG");
            return listener;
        }
    }

    final class Probe implements WebSocket.Listener, AutoCloseable {

        final CompletableFuture<Integer> closeCode = new CompletableFuture<>();
        private final List<JsonNode> frames = new CopyOnWriteArrayList<>();
        private final StringBuilder incoming = new StringBuilder();
        private WebSocket socket;

        @Override
        public CompletableFuture<?> onText(
                WebSocket connection,
                CharSequence text,
                boolean last
        ) {
            incoming.append(text);
            if (last) {
                try {
                    frames.add(json.readTree(incoming.toString()));
                    incoming.setLength(0);
                } catch (Exception exception) {
                    throw new AssertionError("WS 收到了不可解析的响应");
                }
            }
            connection.request(1);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<?> onClose(
                WebSocket connection,
                int status,
                String reason
        ) {
            closeCode.complete(status);
            return CompletableFuture.completedFuture(null);
        }

        String send(String type, Map<String, ?> payload) {
            String requestId = UUID.randomUUID().toString();
            String envelope = json.valueToTree(Map.of(
                    "v", 1,
                    "type", type,
                    "reqId", requestId,
                    "ts", System.currentTimeMillis(),
                    "data", payload
            )).toString();
            socket.sendText(envelope, true).join();
            return requestId;
        }

        JsonNode frame(String type) {
            return frame(frame -> frame.path("type").asText().equals(type));
        }

        JsonNode frame(Predicate<JsonNode> filter) {
            return await().atMost(Duration.ofSeconds(5))
                    .until(() -> frames.stream().filter(filter).findFirst().orElse(null), value -> value != null);
        }

        boolean saw(String type) {
            return frames.stream().anyMatch(frame -> frame.path("type").asText().equals(type));
        }

        @Override
        public void close() {
            socket.abort();
        }
    }
}

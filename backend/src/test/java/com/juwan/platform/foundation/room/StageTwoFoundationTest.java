package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.mapper.MatchSequenceMapper;
import com.juwan.platform.foundation.session.SessionEntry;
import com.juwan.platform.foundation.session.SessionRegistry;
import com.juwan.platform.foundation.session.SessionService;
import com.juwan.platform.foundation.session.WsHandshakeInterceptor;
import com.juwan.platform.foundation.ws.PlatformWebSocketHandler;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StageTwoFoundationTest {

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final MutableClock clock = new MutableClock();
    private final RoomPool pool = new RoomPool(new RoomCodePool(clock), 50);
    private final RoomSchedulerRegistry timers = new RoomSchedulerRegistry(clock);
    private final SensitiveWordDfaFilter words = new SensitiveWordDfaFilter(List.of("bad", "adword"));
    private final WsOutboundRouter outbound = new WsOutboundRouter(json, new SimpleMeterRegistry());
    private final GameCatalog catalog = mock(GameCatalog.class);
    private final List<Object> published = new ArrayList<>();
    private final StubEngine stub = new StubEngine();
    private final RoomService rooms = new RoomService(
            clock,
            pool,
            new RoomRules(
                    words,
                    json,
                    false
            ),
            timers,
            new RoomNotifications(clock, outbound),
            catalog,
            new MatchNumberAllocator(mock(MatchSequenceMapper.class), clock),
            new RateLimiterRegistry(clock),
            words,
            (ApplicationEventPublisher) published::add,
            List.of(stub)
    );
    private final SessionRegistry sessions = new SessionRegistry(clock, 200);
    private final SessionService lifecycle = new SessionService(
            sessions,
            rooms,
            outbound,
            clock
    );
    private final PlatformWebSocketHandler ws = new PlatformWebSocketHandler(
            clock,
            json,
            outbound,
            lifecycle,
            rooms
    );

    @AfterEach
    void releaseThreads() {
        timers.stop();
        ReflectionTestUtils.invokeMethod(outbound, "stop");
    }

    @Test
    void 满额允许重连和顶号且旧连接回调不影响接管的原席() throws Exception {
        ActorPrincipal old = account(8, "tk_old");
        lifecycle.openAccount(old);
        TestSocket first = connect(old, "ws_pc");
        String roomCode = create(
                old,
                GameCode.GOMOKU,
                false,
                2
        ).roomCode();
        for (int i = 1; i < 200; i++) {
            lifecycle.openGuest(guest(i));
        }

        denied(ErrorCode.SESSION_CAPACITY_FULL, () -> lifecycle.openGuest(guest(300)));
        first.drop();
        TestSocket second = connect(old, "ws_pc_reconnect");
        assertThat(second.last("ROOM_SNAPSHOT").path("data").path("seats").get(0)
                .path("connectionStatus").asText()).isEqualTo("ONLINE");

        ActorPrincipal replacement = account(8, "tk_new");
        assertThat(lifecycle.openAccount(replacement).activeRoomCode()).isEqualTo(roomCode);
        assertThat(second.closed.get(2, TimeUnit.SECONDS).getCode()).isEqualTo(4001);
        assertThat(second.last("SYS_SESSION_KICKED").path("data").path("reason").asText())
                .isEqualTo(ErrorCode.SESSION_KICKED.message());
        TestSocket handset = connect(replacement, "ws_phone");
        ws.afterConnectionClosed(second.socket, WsOutboundRouter.SESSION_KICKED);

        JsonNode seat = sync(handset, roomCode).path("seats").get(0);
        assertThat(seat.path("connectionStatus").asText()).isEqualTo("ONLINE");
        assertThat(seat.path("graceDeadlineTs").isNull()).isTrue();
        assertThat(get(replacement, rooms::current).roomCode()).isEqualTo(roomCode);
        assertThat(sessions.size()).isEqualTo(200);
        denied(ErrorCode.SESSION_KICKED, () -> get(old, rooms::current));

        lifecycle.logout(replacement);
        assertThat(sessions.size()).isEqualTo(199);
        denied(ErrorCode.UNAUTHORIZED, () -> get(replacement, rooms::current));
        assertThat(rooms.list(null, null)).isEmpty();
        assertThat(lifecycle.openGuest(guest(300))).isTrue();
    }

    @Test
    void 等待期重连重置准备且同代旧连接关闭不能清除新连接() throws Exception {
        ActorPrincipal host = guest(1);
        ActorPrincipal player = guest(2);
        onlineGuest(host);
        TestSocket original = onlineGuest(player);
        String code = create(
                host,
                GameCode.GOMOKU,
                false,
                2
        ).roomCode();
        join(player, code, null);
        original.frame("ROOM_READY_SET", json.createObjectNode().put("ready", true));
        assertThat(get(host, rooms::current).roomState()).isEqualTo(RoomState.READY);

        original.drop();
        assertThat(get(host, rooms::current).roomState()).isEqualTo(RoomState.WAITING);
        clock.advance(14_999);
        TestSocket resumed = connect(player, "ws_resumed");
        JsonNode playerSeat = sync(resumed, code).path("seats").get(1);
        assertThat(playerSeat.path("ready").asBoolean()).isFalse();
        assertThat(playerSeat.path("connectionStatus").asText()).isEqualTo("ONLINE");

        TestSocket sameToken = connect(player, "ws_same_token");
        assertThat(resumed.closed.get(2, TimeUnit.SECONDS).getCode()).isEqualTo(4001);
        ws.afterConnectionClosed(resumed.socket, WsOutboundRouter.SESSION_KICKED);
        assertThat(sync(sameToken, code).path("seats").get(1).path("connectionStatus").asText()).isEqualTo("ONLINE");
    }

    @Test
    void 心跳刷新活动时间且巡检只处理超过三十秒的旧连接() throws Exception {
        ActorPrincipal host = guest(1);
        TestSocket socket = onlineGuest(host);
        String roomCode = create(
                host,
                GameCode.GOMOKU,
                false,
                2
        ).roomCode();
        clock.advance(25_000);
        String ping = socket.frame("PING", json.createObjectNode());
        assertThat(socket.response("PONG", ping).path("serverTs").asLong()).isEqualTo(clock.millis());

        clock.advance(30_000);
        ReflectionTestUtils.invokeMethod(lifecycle, "sweep");
        assertThat(socket.closed).isNotDone();

        clock.advance(1);
        ReflectionTestUtils.invokeMethod(lifecycle, "sweep");
        assertThat(socket.closed.get(2, TimeUnit.SECONDS).getReason()).isEqualTo("HEARTBEAT_TIMEOUT");
        TestSocket resumed = connect(host, "ws_resumed");
        assertThat(sync(resumed, roomCode).path("seats").get(0).path("connectionStatus").asText())
                .isEqualTo("ONLINE");
    }

    @Test
    void 并发争抢最后一席仅一个请求成功() throws Exception {
        ActorPrincipal host = guest(1);
        onlineGuest(host);
        String code = create(
                host,
                GameCode.GOMOKU,
                false,
                2
        ).roomCode();
        List<ActorPrincipal> contenders = new ArrayList<>();
        for (int i = 2; i <= 9; i++) {
            ActorPrincipal contender = guest(i);
            lifecycle.openGuest(contender);
            contenders.add(contender);
        }
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch ready = new CountDownLatch(contenders.size());

        try (var workers = Executors.newFixedThreadPool(contenders.size())) {
            var results = contenders.stream().map(contender -> workers.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("并发测试未同时触发");
                }
                try {
                    return join(contender, code, null).seatNo();
                } catch (BizException exception) {
                    assertThat(exception.getData()).isEqualTo(Map.of("canSpectate", true));
                    return exception.getErrorCode().code();
                }
            })).toList();

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Integer> codes = new ArrayList<>();
            for (var result : results) {
                codes.add(result.get(5, TimeUnit.SECONDS));
            }
            assertThat(codes).containsExactlyInAnyOrder(1, 4003, 4003, 4003, 4003, 4003, 4003, 4003);
        }
    }

    @Test
    void 禁言玩家创建卧底房返回2005且不占房间名额() {
        ActorPrincipal player = mutedPlayer();
        lifecycle.openAccount(player);

        denied(ErrorCode.USER_MUTED, () -> create(
                player,
                GameCode.UNDERCOVER,
                false,
                5
        ));
        assertThat(rooms.list(null, null)).isEmpty();
    }

    @Test
    void 禁言玩家申请卧底席返回2005并可转观战() {
        ActorPrincipal host = guest(1);
        lifecycle.openGuest(host);
        String roomCode = create(
                host,
                GameCode.UNDERCOVER,
                false,
                5
        ).roomCode();
        ActorPrincipal player = mutedPlayer();
        lifecycle.openAccount(player);

        assertThatExceptionOfType(BizException.class)
                .isThrownBy(() -> join(
                        player,
                        roomCode,
                        null
                ))
                .satisfies(error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.USER_MUTED);
                    assertThat(error.getData()).isEqualTo(Map.of("canSpectate", true));
                });
        assertThat(get(player, rooms::current)).isNull();
        assertThat(watch(player, roomCode).seatNo()).isEqualTo(-1);
        assertThat(get(player, rooms::current).seatRole()).isEqualTo("SPECTATING");
    }

    @Test
    void 公开列表隐藏私有房且入座与观战共用密码窗口() {
        ActorPrincipal host = guest(1);
        ActorPrincipal candidate = guest(2);
        onlineGuest(host);
        lifecycle.openGuest(candidate);
        String code = create(
                host,
                GameCode.GOMOKU,
                true,
                2
        ).roomCode();

        assertThat(rooms.list(null, null)).isEmpty();
        assertThat(rooms.list(GameCode.GOMOKU, RoomState.WAITING)).isEmpty();
        denied(ErrorCode.ROOM_PASSWORD_INVALID, () -> join(candidate, code, null));
        for (int attempt = 0; attempt < 5; attempt++) {
            denied(ErrorCode.ROOM_PASSWORD_INVALID, () -> join(candidate, code, "0000"));
        }
        denied(ErrorCode.RATE_LIMITED, () -> get(candidate, entry -> rooms.join(
                entry,
                code,
                "1234",
                "127.0.0.1",
                true
        )));

        clock.advance(60_000);
        assertThat(join(candidate, code, "1234").seatNo()).isEqualTo(1);
    }

    @Test
    void 观战人数和房间容量均在边界拒绝新请求() {
        ActorPrincipal host = guest(1);
        onlineGuest(host);
        String code = create(
                host,
                GameCode.GOMOKU,
                false,
                2
        ).roomCode();
        for (int i = 2; i <= 7; i++) {
            ActorPrincipal spectator = guest(i);
            lifecycle.openGuest(spectator);
            assertThat(watch(spectator, code).seatNo()).isEqualTo(-1);
        }
        ActorPrincipal extra = guest(8);
        lifecycle.openGuest(extra);
        denied(ErrorCode.ROOM_SPECTATE_DISABLED_OR_FULL, () -> watch(extra, code));

        for (int i = 9; i < 58; i++) {
            ActorPrincipal owner = guest(i);
            lifecycle.openGuest(owner);
            create(
                    owner,
                    GameCode.GOMOKU,
                    false,
                    2
            );
        }
        assertThat(rooms.list(null, null)).hasSize(50);
        denied(ErrorCode.ROOM_CAPACITY_FULL, () -> create(
                extra,
                GameCode.GOMOKU,
                false,
                2
        ));
    }

    @Test
    void 改规则重置全员准备且闲置阈值到达时通知并回收() throws Exception {
        ActorPrincipal host = guest(1);
        ActorPrincipal first = guest(2);
        ActorPrincipal second = guest(3);
        TestSocket hostSocket = onlineGuest(host);
        TestSocket firstSocket = onlineGuest(first);
        TestSocket secondSocket = onlineGuest(second);
        String code = create(
                host,
                GameCode.DRAW_GUESS,
                false,
                4
        ).roomCode();
        join(first, code, null);
        join(second, code, null);
        firstSocket.frame("ROOM_READY_SET", json.createObjectNode().put("ready", true));
        secondSocket.frame("ROOM_READY_SET", json.createObjectNode().put("ready", true));
        assertThat(get(host, rooms::current).roomState()).isEqualTo(RoomState.READY);

        hostSocket.frame(
                "ROOM_UPDATE_RULES",
                json.readTree("""
                        {"roomName":"更新规则","ruleConfig":{"maxRounds":3}}
                        """)
        );
        JsonNode snapshot = sync(hostSocket, code);
        assertThat(snapshot.path("ruleConfig").path("maxRounds").asInt()).isEqualTo(3);
        assertThat(snapshot.path("state").asText()).isEqualTo("WAITING");
        assertThat(snapshot.path("seats").findValues("ready")).allMatch(ready -> !ready.asBoolean());

        RoomIdleSweeper sweeper = new RoomIdleSweeper(
                pool,
                rooms,
                clock
        );
        clock.advance(899_999);
        sweeper.sweep();
        assertThat(get(host, rooms::current)).isNotNull();
        clock.advance(1);
        sweeper.sweep();
        assertThat(hostSocket.last("ROOM_CLOSED").path("data").path("reason").asText()).isEqualTo("IDLE_TIMEOUT");
        assertThat(get(host, rooms::current)).isNull();
        assertThat(rooms.list(null, null)).isEmpty();
    }

    @Test
    void 房主到期跳过更早入座的离线玩家并移交给在线玩家() throws Exception {
        ActorPrincipal host = guest(1);
        ActorPrincipal earliest = guest(2);
        ActorPrincipal next = guest(3);
        TestSocket hostSocket = onlineGuest(host);
        TestSocket earliestSocket = onlineGuest(earliest);
        TestSocket nextSocket = onlineGuest(next);
        String code = create(
                host,
                GameCode.DRAW_GUESS,
                false,
                4
        ).roomCode();
        join(earliest, code, null);
        join(next, code, null);

        hostSocket.drop();
        clock.advance(2000);
        earliestSocket.drop();
        clock.advance(13_000);
        connect(host, "ws_too_late");

        assertThat(nextSocket.last("ROOM_HOST_CHANGED").path("data").path("newHostActorId").asText())
                .isEqualTo(next.actorId());
        assertThat(get(host, rooms::current)).isNull();
        assertThat(get(earliest, rooms::current)).isNotNull();
    }

    @Test
    void 词库严格拦截且聊天脱敏等长不改变标签文本() throws Exception {
        assertThat(words.mask("b Ａ　Ｄword")).isEqualTo("*********");
        denied(ErrorCode.SENSITIVE_WORD_BLOCKED, () -> words.requireClean("Ｂ ａ Ｄ"));
        ActorPrincipal host = guest(1);
        ActorPrincipal spectator = guest(2);
        TestSocket hostSocket = onlineGuest(host);
        TestSocket watcher = onlineGuest(spectator);
        String code = create(
                host,
                GameCode.GOMOKU,
                false,
                2
        ).roomCode();
        watch(spectator, code);

        hostSocket.frame("CHAT_SEND", json.createObjectNode().put("content", "  <em>原文</em> b Ａ　Ｄ\u0007  "));
        JsonNode received = watcher.last("CHAT_MESSAGE").path("data");
        assertThat(received.path("content").asText()).isEqualTo("<em>原文</em> *****");
        assertThat(received.path("channel").asText()).isEqualTo("PUBLIC");

        clock.advance(1499);
        String rejected = hostSocket.frame("CHAT_SEND", json.createObjectNode().put("content", "第二句"));
        JsonNode error = hostSocket.response("ERROR_ACK", rejected);
        assertThat(error.path("code").asInt()).isEqualTo(1003);
        assertThat(error.path("data").path("reqId").asText()).isEqualTo(rejected);

        clock.advance(1);
        String accepted = hostSocket.frame("CHAT_SEND", json.createObjectNode().put("content", "第三句"));
        assertThat(hostSocket.response("CHAT_MESSAGE", accepted).path("data").path("content").asText())
                .isEqualTo("第三句");
    }

    @Test
    void 过期阶段和对局的任务静默退出且本阶段任务正常执行() throws Exception {
        ActorPrincipal host = guest(1);
        onlineGuest(host);
        String code = create(
                host,
                GameCode.GOMOKU,
                false,
                2
        ).roomCode();
        RoomContext room = pool.require(code);
        CountDownLatch stale = new CountDownLatch(1);
        CountDownLatch current = new CountDownLatch(1);

        room.lock.lock();
        try {
            timers.schedule(
                    room,
                    "OLD_PHASE",
                    clock.millis(),
                    stale::countDown
            );
            room.advancePhase();
            timers.schedule(
                    room,
                    "OLD_MATCH",
                    clock.millis(),
                    stale::countDown
            );
            room.match = new MatchStartContext(
                    "test-match",
                    clock.millis(),
                    List.of()
            );
            timers.schedule(
                    room,
                    "CURRENT",
                    clock.millis(),
                    current::countDown
            );
        } finally {
            room.lock.unlock();
        }

        assertThat(current.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(stale.await(250, TimeUnit.MILLISECONDS)).isFalse();
    }

    @Test
    void Stub引擎按视角生成快照并在四十五秒判离后发布一次结算() throws Exception {
        ActorPrincipal host = account(8, "tk_host");
        ActorPrincipal player = guest(1);
        ActorPrincipal spectator = guest(2);
        lifecycle.openAccount(host);
        TestSocket hostSocket = connect(host, "ws_host");
        TestSocket playerSocket = onlineGuest(player);
        TestSocket watcher = onlineGuest(spectator);
        String code = create(
                host,
                GameCode.GOMOKU,
                false,
                2
        ).roomCode();
        join(player, code, null);
        watch(spectator, code);

        playerSocket.frame("ROOM_READY_SET", json.createObjectNode().put("ready", true));
        hostSocket.frame("ROOM_START_GAME", json.createObjectNode());
        assertThat(hostSocket.last("GAME_SNAPSHOT").path("data").path("seatNo").asInt()).isEqualTo(0);
        assertThat(watcher.last("GAME_SNAPSHOT").path("data").path("seatNo").asInt()).isEqualTo(-1);

        for (int i = 3; i < 200; i++) {
            lifecycle.openGuest(guest(i));
        }
        playerSocket.drop();
        assertThat(hostSocket.last("ROOM_PLAYER_OFFLINE").path("data").path("graceDeadlineTs").asLong())
                .isEqualTo(clock.millis() + 45_000);
        clock.advance(16_000);
        ReflectionTestUtils.invokeMethod(lifecycle, "sweep");
        assertThat(sessions.size()).isEqualTo(200);
        TestSocket reconnected = connect(player, "ws_playing_reconnect");
        assertThat(reconnected.last("GAME_SNAPSHOT").path("data").path("seatNo").asInt()).isEqualTo(1);

        reconnected.drop();
        hostSocket.frame("GAME_CMD", json.createObjectNode().put("cmd", "ADVANCE"));
        clock.advance(45_000);
        connect(player, "ws_after_deadline");
        ws.afterConnectionClosed(playerSocket.socket, CloseStatus.GOING_AWAY);

        assertThat(stub.forfeits).isEqualTo(List.of(ForfeitReason.GRACE_TIMEOUT));
        assertThat(get(host, rooms::current).roomState()).isEqualTo(RoomState.SETTLING);
        assertThat(published).singleElement().isInstanceOfSatisfying(MatchSettledEvent.class, event -> {
            assertThat(event.matchNo()).startsWith("M").endsWith("_0001");
            assertThat(event.start().participants()).hasSize(2);
        });

        hostSocket.frame("ROOM_RETURN_WAITING", json.createObjectNode());
        assertThat(get(host, rooms::current).roomState()).isEqualTo(RoomState.WAITING);
        assertThat(stub.forfeits).hasSize(1);
    }

    @Test
    void 对战席与观战席可免密双向切换且刷新回连恢复已接收聊天记录() throws Exception {
        ActorPrincipal host = guest(1);
        ActorPrincipal second = guest(2);
        ActorPrincipal watcher = guest(3);
        TestSocket hostSocket = onlineGuest(host);
        TestSocket secondSocket = onlineGuest(second);
        TestSocket watcherSocket = onlineGuest(watcher);
        String code = create(
                host,
                GameCode.GOMOKU,
                true,
                2
        ).roomCode();

        // 房内仅剩唯一在座玩家时拒绝转为观战，防止误触发空座销毁。
        denied(ErrorCode.ROOM_STATE_INVALID, () -> watch(host, code));

        join(second, code, "1234");
        get(watcher, session -> rooms.join(
                session,
                code,
                "1234",
                "127.0.0.1",
                true
        ));
        secondSocket.frame("ROOM_READY_SET", json.createObjectNode().put("ready", true));
        assertThat(get(host, rooms::current).roomState()).isEqualTo(RoomState.READY);

        hostSocket.frame("CHAT_SEND", json.createObjectNode().put("content", "第一句问候"));
        secondSocket.frame("CHAT_SEND", json.createObjectNode().put("content", "第二句回应"));
        assertThat(watcherSocket.last("CHAT_MESSAGE").path("data").path("content").asText()).isEqualTo("第二句回应");

        // 原房主从对战席切至观战席：免输密码、移交房主皇冠，且房间因人数不足回退 WAITING。
        assertThat(watch(host, code).seatNo()).isEqualTo(-1);
        assertThat(get(host, rooms::current).seatRole()).isEqualTo("SPECTATING");
        assertThat(secondSocket.last("ROOM_HOST_CHANGED").path("data").path("newHostActorId").asText())
                .isEqualTo(second.actorId());
        assertThat(get(second, rooms::current).roomState()).isEqualTo(RoomState.WAITING);

        // 原观战者在私有房有空席时免密直接切入对战席，且聊天记录跨越席位切换完整保留。
        assertThat(join(watcher, code, null).seatNo()).isEqualTo(0);
        assertThat(get(watcher, rooms::current).seatRole()).isEqualTo("SEATED");
        assertThat(secondSocket.last("ROOM_STATE_CHANGED").path("data").has("recentMessages")).isFalse();

        // 模拟页面刷新断开后重连，离线窗口期内对端新消息与历史消息在 ROOM_SNAPSHOT 中一并恢复。
        secondSocket.drop();
        watcherSocket.frame("CHAT_SEND", json.createObjectNode().put("content", "刷新期间的新消息"));
        TestSocket refreshedSecond = connect(second, "ws_second_refreshed");
        JsonNode synced = sync(refreshedSecond, code);
        assertThat(synced.path("recentMessages").findValuesAsText("content"))
                .containsExactly("第一句问候", "第二句回应", "刷新期间的新消息");
    }

    private RoomService.Admission create(
            ActorPrincipal host,
            GameCode game,
            boolean privateRoom,
            int players
    ) {
        when(catalog.requireOpen(game)).thenReturn(new GameCatalog.Game(
                game,
                game.name(),
                2,
                game == GameCode.GOMOKU ? 2 : 6,
                GameCatalog.Status.OPEN,
                json.createObjectNode(),
                "",
                ""
        ));
        return get(host, session -> rooms.create(session, json.createObjectNode()
                .put("gameCode", game.name())
                .put("roomName", "测试房间")
                .put("isPrivate", privateRoom)
                .put("roomPassword", "1234")
                .put("maxPlayers", players)));
    }

    private RoomService.Admission join(
            ActorPrincipal player,
            String code,
            String password
    ) {
        return get(player, session -> rooms.join(
                session,
                code,
                password,
                "127.0.0.1",
                false
        ));
    }

    private RoomService.Admission watch(ActorPrincipal player, String code) {
        return get(player, session -> rooms.join(
                session,
                code,
                null,
                "127.0.0.1",
                true
        ));
    }

    private JsonNode sync(TestSocket socket, String roomCode) throws Exception {
        String request = socket.frame("ROOM_SYNC", json.createObjectNode().put("roomCode", roomCode));
        return socket.response("ROOM_SNAPSHOT", request).path("data");
    }

    private TestSocket onlineGuest(ActorPrincipal principal) {
        lifecycle.openGuest(principal);
        return connect(principal, principal.actorId() + "-ws");
    }

    private TestSocket connect(ActorPrincipal principal, String id) {
        TestSocket test = new TestSocket(principal, id);
        ws.afterConnectionEstablished(test.socket);
        verify(test.socket).setTextMessageSizeLimit(64 * 1024);
        return test;
    }

    private <T> T get(ActorPrincipal principal, Function<SessionEntry, T> action) {
        return sessions.withActive(principal, action);
    }

    private void denied(ErrorCode expected, Runnable action) {
        assertThatExceptionOfType(BizException.class).isThrownBy(action::run)
                .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(expected));
    }

    private ActorPrincipal guest(int id) {
        return new ActorPrincipal(
                "G_%012d".formatted(id),
                null,
                Role.GUEST,
                "tk_g" + id,
                clock.millis() + 86_400_000,
                "游客" + id,
                "avatar_01",
                null
        );
    }

    private ActorPrincipal account(long id, String token) {
        return new ActorPrincipal(
                "U_" + id,
                id,
                Role.USER,
                token,
                clock.millis() + 86_400_000,
                "账号玩家",
                "avatar_02",
                null
        );
    }

    private ActorPrincipal mutedPlayer() {
        return new ActorPrincipal(
                "U_7",
                7L,
                Role.USER,
                "tk_muted",
                clock.millis() + 86_400_000,
                "禁言玩家",
                "avatar_01",
                ClockUtil.toBusinessTime(clock.instant()).plusMinutes(5)
        );
    }

    private final class TestSocket {

        private final WebSocketSession socket = mock(WebSocketSession.class);
        private final AtomicBoolean open = new AtomicBoolean(true);
        private final List<JsonNode> frames = new CopyOnWriteArrayList<>();
        private final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        private int sequence;

        private TestSocket(ActorPrincipal principal, String id) {
            Map<String, Object> attributes = new ConcurrentHashMap<>();
            attributes.put(WsHandshakeInterceptor.ACTOR, principal);
            when(socket.getAttributes()).thenReturn(attributes);
            when(socket.getId()).thenReturn(id);
            when(socket.isOpen()).thenAnswer(ignored -> open.get());
            try {
                doAnswer(call -> {
                    TextMessage message = call.getArgument(0);
                    frames.add(json.readTree(message.getPayload()));
                    return null;
                }).when(socket).sendMessage(any(TextMessage.class));
                doAnswer(call -> {
                    open.set(false);
                    closed.complete(call.getArgument(0));
                    return null;
                }).when(socket).close(any(CloseStatus.class));
            } catch (IOException exception) {
                throw new IllegalStateException(exception);
            }
        }

        private void drop() {
            open.set(false);
            ws.afterConnectionClosed(socket, CloseStatus.GOING_AWAY);
        }

        private String frame(String type, JsonNode data) throws Exception {
            String reqId = "c_" + ++sequence;
            var payload = json.createObjectNode()
                    .put("v", 1)
                    .put("type", type)
                    .put("reqId", reqId)
                    .put("ts", clock.millis());
            payload.set("data", data);
            ws.handleMessage(socket, new TextMessage(json.writeValueAsString(payload)));
            return reqId;
        }

        private JsonNode last(String type) {
            return response(type, null);
        }

        private JsonNode response(String type, String reqId) {
            await().atMost(java.time.Duration.ofSeconds(2)).until(() -> find(type, reqId) != null);
            return find(type, reqId);
        }

        private JsonNode find(String type, String reqId) {
            return frames.stream().filter(frame -> frame.path("type").asText().equals(type)
                            && (reqId == null || frame.path("reqId").asText().equals(reqId)))
                    .reduce((previous, latest) -> latest)
                    .orElse(null);
        }
    }

    private static final class MutableClock extends Clock {

        private final AtomicLong now = new AtomicLong(Instant.parse("2026-11-25T08:00:00Z").toEpochMilli());

        void advance(long millis) {
            now.addAndGet(millis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant(), zone);
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now.get());
        }
    }

    private static final class StubEngine implements GameEngine {

        private final List<ForfeitReason> forfeits = new ArrayList<>();

        @Override
        public GameCode gameCode() {
            return GameCode.GOMOKU;
        }

        @Override
        public GameInitResult initMatch(RoomContext room, MatchStartContext startCtx) {
            room.requireLock();
            return new GameInitResult("stub", EngineDispatchResult.empty());
        }

        @Override
        public EngineDispatchResult handleCommand(
                RoomContext room,
                String actorId,
                String cmdType,
                JsonNode payload,
                long nowMs
        ) {
            room.advancePhase();
            return EngineDispatchResult.empty();
        }

        @Override
        public Object buildSnapshotForViewer(
                RoomContext room,
                ViewerIdentity viewer,
                long nowMs
        ) {
            room.requireLock();
            return Map.of("seatNo", viewer.seatNo());
        }

        @Override
        public EngineDispatchResult onPlayerForfeit(
                RoomContext room,
                String actorId,
                ForfeitReason reason,
                long nowMs
        ) {
            room.requireLock();
            forfeits.add(reason);
            return new EngineDispatchResult(
                    List.of(),
                    List.of(),
                    java.util.Set.of(),
                    new MatchSettledEvent.Settlement(
                            MatchSettledEvent.EndType.EARLY_END,
                            null,
                            List.of()
                    )
            );
        }
    }
}

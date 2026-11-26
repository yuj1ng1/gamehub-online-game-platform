package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.mapper.MatchSequenceMapper;
import com.juwan.platform.foundation.session.SessionRegistry;
import com.juwan.platform.foundation.session.SessionService;
import com.juwan.platform.foundation.session.WsHandshakeInterceptor;
import com.juwan.platform.foundation.ws.PlatformWebSocketHandler;
import com.juwan.platform.foundation.ws.WsEnvelope;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import com.juwan.platform.foundation.ws.WsOutboundRouter.Connection;
import com.juwan.platform.game.drawguess.DrawGuessEngine;
import com.juwan.platform.game.drawguess.WordSnapshotProvider.Word;
import com.juwan.platform.game.gomoku.GomokuEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 使用真实房间服务、引擎与信封路由，以可控时钟验证玩法边界。 */
class StageThreeGamesTest {

    private final ObjectMapper json = new ObjectMapper();
    private final TestClock clock = new TestClock();
    private final ManualTimers timers = new ManualTimers(clock);
    private final RoomPool pool = new RoomPool(new RoomCodePool(clock));
    private final GameCatalog catalog = mock(GameCatalog.class);
    private final MatchSequenceMapper sequence = mock(MatchSequenceMapper.class);
    private final WsOutboundRouter outbound = mock(WsOutboundRouter.class);
    private final List<MatchSettledEvent> published = new ArrayList<>();
    private final SensitiveWordDfaFilter forbidden = new SensitiveWordDfaFilter(List.of("bad"));
    private List<Word> stock = words(60, "Game");
    private final RoomService rooms = new RoomService(
            clock,
            pool,
            new RoomRules(forbidden, json),
            timers,
            new RoomNotifications(clock, outbound),
            catalog,
            new MatchNumberAllocator(sequence, clock),
            new RateLimiterRegistry(clock),
            forbidden,
            (ApplicationEventPublisher) event -> published.add((MatchSettledEvent) event),
            List.of(new GomokuEngine(json), new DrawGuessEngine(() -> stock, json))
    );
    private final SessionRegistry sessions = new SessionRegistry(clock);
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
    private String roomCode;
    private int nextId;

    @AfterEach
    void stopTimers() {
        timers.stop();
    }

    @Test
    void 黑棋长连获胜并完整重连且原席再开互换执子() throws Exception {
        Gomoku game = gomoku(45);
        Client spectator = spectate();
        int[] blackOrder = {0, 1, 2, 4, 5, 3};
        for (int step = 0; step < blackOrder.length; step++) {
            game.black.place(blackOrder[step], 7);
            if (step < blackOrder.length - 1) {
                game.white.place(step * 2, 2);
            }
        }

        JsonNode settlement = spectator.latest("MATCH_SETTLED");
        assertThat(settlement.path("winnerActorId").asText()).isEqualTo(game.black.id());
        assertThat(settlement.path("endType").asText()).isEqualTo("NORMAL");
        assertThat(settlement.path("stepCount").asInt()).isEqualTo(11);
        assertThat(settlement.path("winningLine")).hasSize(6);
        assertThat(settlement.path("winningLine").path(5)).isEqualTo(json.readTree("[5,7]"));
        assertThat(published).singleElement().satisfies(result ->
                assertThat(result.result().results()).hasSize(2));

        Client reconnected = reconnect(spectator);
        assertThat(reconnected.latest("GAME_SNAPSHOT").path("winningLine")).isEqualTo(settlement.path("winningLine"));
        assertThat(reconnected.latest("MATCH_SETTLED")).isEqualTo(settlement);

        game.host.send("ROOM_RETURN_WAITING", json.createObjectNode());
        ready(game.guest());
        start(game.host);
        JsonNode after = game.host.latest("GAME_SNAPSHOT");
        assertThat(after.path("blackActorId").asText()).isEqualTo(game.white.id());
        assertThat(after.path("whiteActorId").asText()).isEqualTo(game.black.id());
        assertThat(after.path("stepCount").asInt()).isZero();
    }

    @Test
    void 非回合越界重落非法数值及不足六手认输均拒绝() throws Exception {
        Gomoku game = gomoku(45);
        game.white.reject(game.white.place(1, 1), 6001);
        game.black.reject(game.black.place(-1, 1), 6001);
        game.black.reject(game.black.place(15, 1), 6001);
        game.black.reject(game.black.command("PLACE_STONE", json.createObjectNode().put("x", 2.5).put("y", 4)), 6001);
        for (int i = 0; i < 3; i++) {
            game.black.place(i, 0);
            if (i == 0) {
                game.white.reject(game.white.place(0, 0), 6001);
            }
            if (i == 2) {
                game.black.reject(game.black.command("SURRENDER"), 6001);
            }
            game.white.place(i, 1);
        }
        game.black.command("SURRENDER");
        assertThat(game.host.latest("MATCH_SETTLED").path("winnerActorId").asText()).isEqualTo(game.white.id());
        assertThat(game.host.latest("MATCH_SETTLED").path("endType").asText()).isEqualTo("EARLY_END");
    }

    @Test
    void 无连五的二百二十五手满盘以平局结算() throws Exception {
        Gomoku game = gomoku(45);
        var black = new ArrayList<int[]>();
        var white = new ArrayList<int[]>();
        for (int x = 0; x < 15; x++) {
            for (int y = 0; y < 15; y++) {
                // 横向每两格换色、纵向每格换色，这个满盘的四个方向都没有五连。
                var moves = (x / 2 + y) % 2 == 0 ? black : white;
                moves.add(new int[]{x, y});
            }
        }
        for (int step = 0; step < black.size(); step++) {
            int[] move = black.get(step);
            game.black.place(move[0], move[1]);
            if (step < white.size()) {
                int[] response = white.get(step);
                game.white.place(response[0], response[1]);
            }
        }
        JsonNode settlement = game.host.latest("MATCH_SETTLED");
        assertThat(settlement.path("reason").asText()).isEqualTo("BOARD_FULL");
        assertThat(settlement.path("stepCount").asInt()).isEqualTo(225);
        assertThat(settlement.path("standings")).allSatisfy(row ->
                assertThat(row.path("outcome").asText()).isEqualTo("DRAW"));
    }

    @Test
    void 悔棋立即扣次主钟不停超时拒绝并可同意回退最后一手() throws Exception {
        Gomoku game = gomoku(30);
        game.black.place(7, 7);
        long originalDeadline = game.black.event("STONE_PLACED").path("turnDeadlineTs").asLong();
        game.black.command("REQUEST_UNDO");
        JsonNode ask = game.white.event("NEGOTIATE_ASK");
        assertThat(ask.path("expireTs").asLong()).isEqualTo(clock.millis() + 10_000);
        assertThat(ask.path("remaining").asInt()).isEqualTo(1);

        timers.advanceBy(9999);
        assertThat(game.white.countEvent("NEGOTIATE_RESULT")).isZero();
        timers.advanceBy(1);
        assertThat(game.white.event("NEGOTIATE_RESULT").path("accepted").asBoolean()).isFalse();
        assertThat(game.white.sync().path("turnDeadlineTs").asLong()).isEqualTo(originalDeadline);

        game.black.command("REQUEST_UNDO");
        game.white.respond(true);
        JsonNode rollback = game.white.event("NEGOTIATE_RESULT");
        assertThat(rollback.path("rolledBackMove").path("stepNo").asInt()).isEqualTo(1);
        assertThat(rollback.path("turnDeadlineTs").asLong()).isEqualTo(clock.millis() + 30_000);
        JsonNode board = game.black.sync();
        assertThat(board.path("board").path(7).path(7).asInt()).isZero();
        assertThat(board.path("stepCount").asInt()).isZero();
        game.black.place(7, 7);
        game.black.reject(game.black.command("REQUEST_UNDO"), 6001);
    }

    @Test
    void 步数变化后不能同意旧悔棋且十手后求和每人最多两次() throws Exception {
        Gomoku game = gomoku(45);
        game.black.place(0, 0);
        game.black.reject(game.black.command("REQUEST_DRAW"), 6001);
        game.black.command("REQUEST_UNDO");
        game.white.place(0, 1);
        game.white.respond(true);
        assertThat(game.white.event("NEGOTIATE_RESULT").path("accepted").asBoolean()).isFalse();
        assertThat(game.black.sync().path("stepCount").asInt()).isEqualTo(2);
        for (int i = 1; i < 5; i++) {
            game.black.place(i * 2, 0);
            game.white.place(i * 2, 1);
        }

        game.white.command("REQUEST_DRAW");
        long original = game.black.sync().path("turnDeadlineTs").asLong();
        timers.advanceBy(10_000);
        assertThat(game.black.event("NEGOTIATE_RESULT").path("accepted").asBoolean()).isFalse();
        assertThat(game.black.sync().path("turnDeadlineTs").asLong()).isEqualTo(original);

        game.white.command("REQUEST_DRAW");
        game.black.respond(false);
        game.white.reject(game.white.command("REQUEST_DRAW"), 6001);
        game.black.command("REQUEST_DRAW");
        game.white.respond(true);
        assertThat(game.black.latest("MATCH_SETTLED").path("outcomeByActor").path(game.black.id()).asText())
                .isEqualTo("DRAW");
    }

    @Test
    void 双离线步时先到判无效且四十五秒任务不能覆盖结果() throws Exception {
        Gomoku game = gomoku(30);
        Client spectator = spectate();
        timers.advanceBy(1000);
        game.black.drop();
        game.white.drop();
        timers.advanceBy(29_000);
        assertThat(spectator.latest("MATCH_SETTLED").path("endType").asText()).isEqualTo("INVALID");
        assertThat(spectator.latest("MATCH_SETTLED").path("reason").asText()).isEqualTo("BOTH_OFFLINE");
        assertThat(published).isEmpty();
        timers.advanceBy(16_000);
        assertThat(spectator.count("MATCH_SETTLED")).isEqualTo(1);
    }

    @Test
    void 双离线宽限先到判无效且双方均不计判负() throws Exception {
        Gomoku game = gomoku(60);
        Client spectator = spectate();
        timers.advanceBy(1_000);
        game.black.drop();
        game.white.drop();

        timers.advanceBy(44_999);
        assertThat(spectator.count("MATCH_SETTLED")).isZero();
        timers.advanceBy(1);
        JsonNode settled = spectator.latest("MATCH_SETTLED");
        assertThat(settled.path("endType").asText()).isEqualTo("INVALID");
        assertThat(settled.path("reason").asText()).isEqualTo("BOTH_OFFLINE");
        assertThat(settled.path("standings")).hasSize(2).allSatisfy(standing ->
                assertThat(standing.path("forfeit")).isEqualTo(BooleanNode.FALSE)
        );

        timers.advanceBy(14_000);
        assertThat(spectator.count("MATCH_SETTLED")).isEqualTo(1);
        assertThat(published).isEmpty();
    }

    @Test
    void 单方重连续接原步时而到期不重连由先到的判离结算() throws Exception {
        Gomoku game = gomoku(60);
        long deadline = game.black.sync().path("turnDeadlineTs").asLong();
        game.white.drop();
        timers.advanceBy(1000);
        Client restored = reconnect(game.white);
        assertThat(restored.latest("GAME_SNAPSHOT").path("turnDeadlineTs").asLong()).isEqualTo(deadline);
        restored.drop();
        timers.advanceBy(45_000);
        assertThat(game.black.latest("MATCH_SETTLED").path("reason").asText()).isEqualTo("GRACE_TIMEOUT");
        assertThat(game.black.latest("MATCH_SETTLED").path("winnerActorId").asText()).isEqualTo(game.black.id());
        timers.advanceBy(14_000);
        assertThat(published).hasSize(1);
    }

    @Test
    void 词库不足不分配编号并按实际开局人数取自动大轮数() throws Exception {
        Client host = host(GameCode.DRAW_GUESS, 4, json.createObjectNode());
        Client guesser = player(false);
        stock = words(11, "Game");
        host.reject(start(host), 4009);
        assertThat(host.latest("ROOM_STATE_CHANGED").path("state").asText()).isEqualTo("READY");
        verifyNoInteractions(sequence);
        assertThat(host.count("GAME_SNAPSHOT")).isZero();

        stock = words(12, "Game");
        start(host);
        assertThat(host.latest("GAME_SNAPSHOT").path("maxRounds").asInt()).isEqualTo(2);
        assertThat(guesser.latest("GAME_SNAPSHOT").path("candidateWords").isNull()).isTrue();
    }

    @Test
    void 选词超时选择第一项分类提示按半程触发且后续仍用开局词库() throws Exception {
        Client host = host(GameCode.DRAW_GUESS, 4, json.createObjectNode());
        Client guesser = player(false);
        Client watcher = spectate();
        start(host);
        JsonNode original = host.event("DRAW_CANDIDATE_WORDS").path("words");
        assertThat(watcher.latest("GAME_SNAPSHOT").path("candidateWords").isNull()).isTrue();
        assertThat(watcher.countEvent("DRAW_CANDIDATE_WORDS")).isZero();
        stock = words(60, "New");

        timers.advanceBy(10_000);
        assertThat(host.event("DRAW_WORD_SELECTED").path("selectedWord").asText()).isEqualTo(original.get(0).asText());
        for (Client viewer : List.of(guesser, watcher)) {
            var drawing = viewer.sync();
            assertThat(drawing.path("selectedWord").isNull()).isTrue();
            assertThat(drawing.path("candidateWords").isNull()).isTrue();
            assertThat(drawing.path("wordLength").asInt()).isPositive();
            assertThat(viewer.countEvent("DRAW_WORD_SELECTED")).isZero();
        }
        timers.advanceBy(29_999);
        assertThat(guesser.countEvent("DRAW_HINT_REVEALED")).isZero();
        timers.advanceBy(1);
        assertThat(watcher.event("DRAW_HINT_REVEALED").path("hintCategory").asText()).isEqualTo("词类");
        timers.advanceBy(35_000);
        var secondChoices = guesser.event("DRAW_CANDIDATE_WORDS").path("words");
        assertThat(secondChoices).allSatisfy(word -> {
            assertThat(word.asText()).startsWith("Game");
            assertThat(original).doesNotContain(word);
        });
    }

    @Test
    void 禁言可猜中且原文不入公屏画手已猜中与旁观频道均隔离() throws Exception {
        Client host = host(GameCode.DRAW_GUESS, 4, json.createObjectNode());
        Client muted = player(true);
        Client other = player(false);
        Client observer = spectate();
        Client secondObserver = spectate();
        start(host);
        String answer = pick(host);

        host.reject(host.chat(answer), 6001);
        assertThat(host.latest("ERROR_ACK").path("msg").asText()).isEqualTo("作画回合不可发言");
        muted.reject(muted.chat("猜不中"), 2005);
        observer.chat(answer);
        assertThat(secondObserver.latest("CHAT_MESSAGE").path("channel").asText()).isEqualTo("SPECTATOR");
        assertThat(host.count("CHAT_MESSAGE")).isZero();
        assertThat(other.count("CHAT_MESSAGE")).isZero();
        assertThat(observer.countEvent("DRAW_GUESS_HIT")).isZero();

        other.chat("bad");
        assertThat(host.latest("CHAT_MESSAGE").path("content").asText()).isEqualTo("***");
        timers.advanceBy(1500);
        String req = muted.chat(" （" + answer.toUpperCase(java.util.Locale.ROOT) + "）！ ");
        assertThat(muted.reply(req).path("data").path("scoreGain").asInt()).isEqualTo(3);
        assertThat(other.event("DRAW_PLAYER_GUESSED").path("actorId").asText()).isEqualTo(muted.id());
        assertThat(other.countEvent("DRAW_GUESS_HIT")).isZero();
        assertThat(other.count("CHAT_MESSAGE")).isEqualTo(1);
        assertThat(other.sync().path("selectedWord").isNull()).isTrue();
        assertThat(observer.sync().path("selectedWord").isNull()).isTrue();
        timers.advanceBy(1500);
        muted.reject(muted.chat("公屏"), 6001);
        other.chat(answer);
        JsonNode revealed = observer.event("DRAW_ROUND_SETTLED");
        assertThat(revealed.path("selectedWord").asText()).isEqualTo(answer);
        assertThat(revealed.path("roundScores").path(host.id()).asInt()).isEqualTo(3);
        assertThat(revealed.path("roundScores").path(other.id()).asInt()).isEqualTo(2);
    }

    @Test
    void 笔迹整批校验与橡皮覆白并且八千点撤销清空不回退() throws Exception {
        Client host = host(GameCode.DRAW_GUESS, 4, json.createObjectNode());
        Client watcher = spectate();
        player(false);
        start(host);
        pick(host);

        host.reject(host.command("DRAW_STROKE_APPEND", stroke(1, 1).put("tool", "SPRAY")), 6001);
        host.reject(host.command("DRAW_STROKE_APPEND", stroke(1, 1).put("widthLevel", "XXL")), 6001);
        host.reject(host.command("DRAW_STROKE_APPEND", stroke(1, 1).put("color", "green")), 6001);
        ObjectNode invalid = stroke(1, 1);
        invalid.withArray("points").addArray().add(1.01).add(0);
        host.reject(host.command("DRAW_STROKE_APPEND", invalid), 6001);
        assertThat(watcher.sync().path("totalReceivedPoints").asInt()).isZero();

        host.command("DRAW_STROKE_APPEND", stroke(1, 3999).put("color", "#aB12ff").put("widthLevel", "XS"));
        JsonNode ink = watcher.event("DRAW_STROKE_APPEND");
        assertThat(ink.path("color").asText()).isEqualTo("#AB12FF");
        assertThat(ink.path("widthRatio").asDouble()).isEqualTo(0.003);
        host.command("DRAW_STROKE_APPEND", stroke(2, 4001).put("tool", "ERASER")
                .put("color", "#123456").put("widthLevel", "XL"));
        JsonNode erased = watcher.event("DRAW_STROKE_APPEND");
        assertThat(erased.path("color").asText()).isEqualTo("#FFFFFF");
        assertThat(erased.path("widthRatio").asDouble()).isEqualTo(0.034);
        assertThat(erased.path("totalReceivedPoints").asInt()).isEqualTo(8000);
        JsonNode restored = watcher.sync();
        assertThat(restored.path("strokeStack")).hasSize(2);

        host.command("UNDO_STROKE");
        assertThat(watcher.sync().path("totalReceivedPoints").asInt()).isEqualTo(8000);
        assertThat(watcher.event("DRAW_STROKE_UNDONE").path("strokeId").asInt()).isEqualTo(2);
        host.command("CLEAR_CANVAS");
        assertThat(watcher.sync().path("strokeStack")).isEmpty();
        assertThat(watcher.sync().path("totalReceivedPoints").asInt()).isEqualTo(8000);
        host.reject(host.command("DRAW_STROKE_APPEND", stroke(3, 1)), 6001);
    }

    @Test
    void 画手十秒短线恢复原阶段再次离线满期切轮并保留猜词得分() throws Exception {
        Client host = host(GameCode.DRAW_GUESS, 4, json.createObjectNode());
        Client first = player(false);
        Client second = player(false);
        start(host);
        String answer = pick(host);
        first.chat(answer);
        long deadline = second.event("DRAW_ROUND_STARTED").path("deadlineTs").asLong();
        host.drop();
        timers.advanceBy(9000);
        Client restored = reconnect(host);
        assertThat(restored.latest("GAME_SNAPSHOT").path("selectedWord").asText()).isEqualTo(answer);
        assertThat(restored.latest("GAME_SNAPSHOT").path("deadlineTs").asLong()).isEqualTo(deadline);
        timers.advanceBy(1000);
        assertThat(second.countEvent("DRAW_ROUND_SETTLED")).isZero();
        restored.drop();
        timers.advanceBy(10_000);
        JsonNode subResult = second.event("DRAW_ROUND_SETTLED");
        assertThat(subResult.path("drawerOffline").asBoolean()).isTrue();
        assertThat(subResult.path("roundScores").path(host.id()).asInt()).isZero();
        assertThat(subResult.path("roundScores").path(first.id()).asInt()).isEqualTo(3);
        timers.advanceBy(5000);
        assertThat(first.event("DRAW_ROUND_PICKING").path("drawerActorId").asText()).isEqualTo(first.id());
    }

    @Test
    void 不足两人时等待宽限期可恢复且到期有效小回合并列第一均胜() throws Exception {
        Client host = host(GameCode.DRAW_GUESS, 4, json.createObjectNode());
        Client other = player(false);
        start(host);
        pick(host);
        host.drop();
        timers.advanceBy(15_000);
        assertThat(other.sync().path("phase").asText()).isEqualTo("WAITING_FOR_PLAYERS");

        Client restored = reconnect(host);
        assertThat(other.event("DRAW_ROUND_PICKING").path("drawerActorId").asText()).isEqualTo(other.id());
        pick(other);
        restored.drop();
        timers.advanceBy(60_000);
        timers.advanceBy(5000);
        JsonNode result = other.latest("MATCH_SETTLED");
        assertThat(result.path("endType").asText()).isEqualTo("EARLY_END");
        assertThat(result.path("standings")).hasSize(2).allSatisfy(row -> {
            assertThat(row.path("rankNo").asInt()).isEqualTo(1);
            assertThat(row.path("outcome").asText()).isEqualTo("WIN");
            assertThat(row.path("inGameRole").asText()).isEqualTo("PLAYER");
        });
        assertThat(published).singleElement().satisfies(event ->
                assertThat(event.result().results()).allSatisfy(row -> assertThat(row.inGameRole()).isEqualTo("PLAYER")));
        assertThat(other.count("MATCH_SETTLED")).isEqualTo(1);
    }

    @Test
    void 选词期间主动退房且无法凑足新回合时未完成有效小回合判无效() throws Exception {
        Client host = host(GameCode.DRAW_GUESS, 4, json.createObjectNode());
        Client other = player(false);
        start(host);
        host.send("ROOM_LEAVE", json.createObjectNode());
        assertThat(other.event("DRAW_ROUND_SETTLED").path("selectedWord").isNull()).isTrue();
        timers.advanceBy(5000);
        assertThat(other.latest("MATCH_SETTLED").path("endType").asText()).isEqualTo("INVALID");
        assertThat(published).isEmpty();
    }

    @Test
    void 四人局默认为一轮且第三名猜中得一分并按开画名单奖励画手() throws Exception {
        Client host = host(GameCode.DRAW_GUESS, 4, json.createObjectNode());
        Client a = player(false);
        Client b = player(false);
        Client c = player(false);
        start(host);
        assertThat(host.latest("GAME_SNAPSHOT").path("maxRounds").asInt()).isEqualTo(1);
        String answer = pick(host);
        a.chat(answer);
        b.chat(answer);
        c.chat(answer);
        assertThat(c.event("DRAW_GUESS_HIT").path("scoreGain").asInt()).isEqualTo(1);
        JsonNode gains = a.event("DRAW_ROUND_SETTLED").path("roundScores");
        assertThat(gains.path(host.id()).asInt()).isEqualTo(3);
        assertThat(gains.path(a.id()).asInt()).isEqualTo(3);
        assertThat(gains.path(b.id()).asInt()).isEqualTo(2);
        assertThat(gains.path(c.id()).asInt()).isEqualTo(1);
    }

    private Gomoku gomoku(int seconds) throws Exception {
        Client host = host(GameCode.GOMOKU, 2, json.createObjectNode().put("stepLimitSec", seconds));
        Client guest = player(false);
        start(host);
        boolean hostBlack = host.latest("GAME_SNAPSHOT").path("blackActorId").asText().equals(host.id());
        return new Gomoku(
                host,
                guest,
                hostBlack ? host : guest,
                hostBlack ? guest : host
        );
    }

    private Client host(GameCode game, int capacity, JsonNode rules) throws Exception {
        Client host = newPlayer(false);
        when(catalog.requireOpen(game)).thenReturn(new GameCatalog.Game(
                game,
                game.name(),
                2,
                capacity,
                GameCatalog.Status.OPEN,
                json.createObjectNode(),
                "",
                ""
        ));
        ObjectNode input = json.createObjectNode()
                .put("gameCode", game.name())
                .put("roomName", "对局测试")
                .put("maxPlayers", capacity);
        input.set("ruleConfig", rules);
        roomCode = sessions.withActive(host.principal, session -> rooms.create(session, input)).roomCode();
        return host;
    }

    private Client player(boolean muted) throws Exception {
        Client client = newPlayer(muted);
        join(client, false);
        ready(client);
        return client;
    }

    private Client spectate() throws Exception {
        Client client = newPlayer(false);
        join(client, true);
        return client;
    }

    private void join(Client client, boolean spectator) {
        sessions.withActive(client.principal, session -> rooms.join(
                session,
                roomCode,
                null,
                "127.0.0.1",
                spectator
        ));
    }

    private Client newPlayer(boolean muted) throws Exception {
        long id = ++nextId;
        ActorPrincipal principal = new ActorPrincipal(
                "U_" + id,
                id,
                Role.USER,
                "test-generation-" + id,
                clock.millis() + 86_400_000,
                "玩家" + id,
                "avatar_01",
                muted ? ClockUtil.toBusinessTime(clock.instant()).plusMinutes(30) : null
        );
        lifecycle.openAccount(principal);
        return new Client(principal);
    }

    private Client reconnect(Client client) throws Exception {
        client.drop();
        return new Client(client.principal);
    }

    private String start(Client client) throws Exception {
        return client.send("ROOM_START_GAME", json.createObjectNode());
    }

    private void ready(Client client) throws Exception {
        client.send("ROOM_READY_SET", json.createObjectNode().put("ready", true));
    }

    private String pick(Client drawer) throws Exception {
        drawer.command("DRAW_PICK_WORD", json.createObjectNode().put("index", 0));
        return drawer.event("DRAW_WORD_SELECTED").path("selectedWord").asText();
    }

    private ObjectNode stroke(int id, int count) {
        ObjectNode data = json.createObjectNode().put("strokeId", id);
        var points = data.putArray("points");
        for (int i = 0; i < count; i++) {
            points.addArray().add(0).add(1);
        }
        return data;
    }

    private static List<Word> words(int count, String prefix) {
        return IntStream.range(0, count)
                .mapToObj(index -> prefix + index)
                .map(word -> new Word(
                        word,
                        word.length(),
                        "词类"
                ))
                .toList();
    }

    private record Gomoku(Client host, Client guest, Client black, Client white) {
    }

    private final class Client {
        private final ActorPrincipal principal;
        private final WebSocketSession socket = mock(WebSocketSession.class);
        private final List<WsEnvelope> frames = new ArrayList<>();
        private int req;
        private boolean open = true;

        private Client(ActorPrincipal principal) {
            this.principal = principal;
            Connection connection = mock(Connection.class);
            when(connection.id()).thenReturn(principal.actorId() + "/" + System.identityHashCode(this));
            when(connection.isOpen()).thenAnswer(ignored -> open);
            Map<String, Object> attributes = new HashMap<>();
            attributes.put(WsHandshakeInterceptor.ACTOR, principal);
            when(socket.getAttributes()).thenReturn(attributes);
            when(outbound.wrap(socket)).thenReturn(connection);
            doAnswer(call -> {
                frames.add(call.getArgument(1));
                return null;
            }).when(outbound).send(org.mockito.ArgumentMatchers.eq(connection), any(WsEnvelope.class));
            ws.afterConnectionEstablished(socket);
        }

        String id() {
            return principal.actorId();
        }

        void drop() {
            if (open) {
                open = false;
                ws.afterConnectionClosed(socket, CloseStatus.GOING_AWAY);
            }
        }

        String send(String type, ObjectNode data) throws Exception {
            String request = "c_" + ++req;
            ObjectNode frame = json.createObjectNode()
                    .put("v", 1)
                    .put("type", type)
                    .put("reqId", request)
                    .put("ts", clock.millis());
            frame.set("data", data);
            ws.handleMessage(socket, new TextMessage(json.writeValueAsBytes(frame)));
            return request;
        }

        String command(String name, ObjectNode data) throws Exception {
            return send("GAME_CMD", data.put("cmd", name));
        }

        String command(String name) throws Exception {
            return command(name, json.createObjectNode());
        }

        String place(int x, int y) throws Exception {
            return command("PLACE_STONE", json.createObjectNode().put("x", x).put("y", y));
        }

        void respond(boolean accept) throws Exception {
            command("RESPOND_NEGOTIATE", json.createObjectNode()
                    .put("requestId", event("NEGOTIATE_ASK").path("requestId").asText())
                    .put("accept", accept));
        }

        String chat(String content) throws Exception {
            return send("CHAT_SEND", json.createObjectNode().put("content", content));
        }

        JsonNode sync() throws Exception {
            send("ROOM_SYNC", json.createObjectNode().put("roomCode", roomCode));
            return latest("GAME_SNAPSHOT");
        }

        JsonNode reply(String request) {
            return json.valueToTree(frames.stream().filter(frame -> request.equals(frame.reqId())).findFirst()
                    .orElseThrow(() -> new AssertionError("没有回执 " + request)));
        }

        void reject(String request, int code) {
            assertThat(reply(request).path("code").asInt()).isEqualTo(code);
        }

        JsonNode latest(String type) {
            return frames.reversed().stream().filter(frame -> type.equals(frame.type()))
                    .map(frame -> (JsonNode) json.valueToTree(frame.data()))
                    .findFirst().orElseThrow(() -> new AssertionError("没有收到 " + type));
        }

        JsonNode event(String type) {
            return frames.reversed().stream().filter(frame -> "GAME_EVENT".equals(frame.type()))
                    .map(frame -> (JsonNode) json.valueToTree(frame.data()))
                    .filter(data -> type.equals(data.path("eventType").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError("没有收到 " + type));
        }

        long count(String type) {
            return frames.stream().filter(frame -> type.equals(frame.type())).count();
        }

        long countEvent(String type) {
            return frames.stream().filter(frame -> "GAME_EVENT".equals(frame.type()))
                    .map(frame -> (JsonNode) json.valueToTree(frame.data()))
                    .filter(data -> type.equals(data.path("eventType").asText()))
                    .count();
        }
    }

    private static final class TestClock extends Clock {
        long now = Instant.parse("2026-11-25T08:00:00Z").toEpochMilli();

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
            return Instant.ofEpochMilli(now);
        }
    }

    /** 顺序推进真实底座登记的回调，生产调度器的三元组另有阶段二回归测试。 */
    private static final class ManualTimers extends RoomSchedulerRegistry {
        private final TestClock clock;
        private final Map<String, Task> tasks = new LinkedHashMap<>();

        ManualTimers(TestClock clock) {
            super(clock);
            this.clock = clock;
        }

        @Override
        void schedule(RoomContext room, String key, long deadlineTs, Runnable callback) {
            room.requireLock();
            tasks.put(key, new Task(
                    key,
                    room,
                    deadlineTs,
                    callback
            ));
        }

        @Override
        void cancel(RoomContext room, String key) {
            room.requireLock();
            tasks.remove(key);
        }

        @Override
        void cancelRoom(RoomContext room) {
            room.requireLock();
            tasks.values().removeIf(task -> task.room() == room);
        }

        void advanceBy(long milliseconds) {
            long target = clock.now + milliseconds;
            while (true) {
                Task earliest = tasks.values().stream()
                        .filter(task -> task.deadlineTs() <= target)
                        .min(Comparator.comparingLong(Task::deadlineTs))
                        .orElse(null);
                if (earliest == null) {
                    clock.now = target;
                    return;
                }
                tasks.remove(earliest.key());
                clock.now = Math.max(clock.now, earliest.deadlineTs());
                earliest.room().lock.lock();
                try {
                    earliest.callback().run();
                } finally {
                    earliest.room().lock.unlock();
                }
            }
        }

        private record Task(String key, RoomContext room, long deadlineTs, Runnable callback) {
        }
    }
}

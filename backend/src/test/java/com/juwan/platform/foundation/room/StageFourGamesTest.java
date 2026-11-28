package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.RoomTimerTestSupport.ManualTimers;
import com.juwan.platform.foundation.room.RoomTimerTestSupport.TestClock;
import com.juwan.platform.foundation.room.mapper.MatchSequenceMapper;
import com.juwan.platform.foundation.session.SessionRegistry;
import com.juwan.platform.foundation.session.SessionService;
import com.juwan.platform.foundation.ws.WsEnvelope;
import com.juwan.platform.foundation.ws.WsEnvelope.Inbound;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import com.juwan.platform.foundation.ws.WsOutboundRouter.Connection;
import com.juwan.platform.game.minesweeper.MinesweeperEngine;
import com.juwan.platform.game.undercover.UndercoverEngine;
import com.juwan.platform.game.undercover.WordSnapshotProvider.WordPair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 用真实房间服务和可控时钟验证局内状态、分视角消息及终局，不启动 WebSocket 网络。 */
class StageFourGamesTest {

    private final ObjectMapper json = new ObjectMapper();
    private final TestClock clock = new TestClock();
    private final ManualTimers timers = new ManualTimers(clock);
    private final RoomPool pool = new RoomPool(new RoomCodePool(clock), 50);
    private final GameCatalog catalog = mock(GameCatalog.class);
    private final MatchSequenceMapper sequence = mock(MatchSequenceMapper.class);
    private final WsOutboundRouter router = mock(WsOutboundRouter.class);
    private final SensitiveWordDfaFilter filter = new SensitiveWordDfaFilter(List.of("bad"));
    private final List<MatchSettledEvent> settled = new ArrayList<>();
    private List<WordPair> stock = List.of(new WordPair("苹果", "梨"));
    private final RoomService rooms = new RoomService(
            clock,
            pool,
            new RoomRules(
                    filter,
                    json,
                    true
            ),
            timers,
            new RoomNotifications(clock, router),
            catalog,
            new MatchNumberAllocator(sequence, clock),
            new RateLimiterRegistry(clock),
            filter,
            (ApplicationEventPublisher) event -> settled.add((MatchSettledEvent) event),
            List.of(
                    new UndercoverEngine(
                            () -> stock,
                            filter,
                            true
                    ),
                    new MinesweeperEngine(json, true)
            )
    );
    private final SessionRegistry sessions = new SessionRegistry(clock, 200);
    private final SessionService lifecycle = new SessionService(
            sessions,
            rooms,
            router,
            clock
    );
    private int nextUser = 1;

    @AfterEach
    void stopTimers() {
        timers.stop();
    }

    @Test
    void 私人发词无角色且亮票和出局只公开阵营与旁观聊天隔离() {
        Game game = undercover(4, false);
        game.start();
        Client spy = game.player(0);
        Client civilian = game.player(1);
        Client eliminated = game.player(2);
        Client viewer = game.viewer();

        assertThat(spy.event("UNDERCOVER_WORD_DEALT").path("myWord").asText()).isEqualTo("银杏");
        assertThat(civilian.event("UNDERCOVER_WORD_DEALT").path("myWord").asText()).isEqualTo("雪松");
        for (Client member : game.players()) {
            assertThat(member.event("UNDERCOVER_WORD_DEALT").path("hasWord").asBoolean()).isTrue();
            assertThat(member.event("UNDERCOVER_WORD_DEALT").has("role")).isFalse();
            assertThat(member.countEvent("UNDERCOVER_WORD_DEALT")).isEqualTo(1);
        }
        assertThat(viewer.event("UNDERCOVER_WORD_DEALT").path("myWord").asText()).isEmpty();
        assertThat(viewer.event("UNDERCOVER_WORD_DEALT").has("hasWord")).isFalse();
        assertThat(viewer.snapshot().toString()).doesNotContain("雪松", "银杏", "eliminatedRole");
        assertThat(viewer.latest("ROOM_SNAPSHOT").path("ruleConfig").has("testFixture")).isFalse();

        timers.advanceBy(10_000);
        assertThat(stage(viewer).path("currentSpeakerSeat").asInt()).isZero();
        assertThat(deadline(viewer)).isEqualTo(clock.now + 45_000);
        reject(() -> speech(civilian, "插话"), ErrorCode.GAME_ACTION_DENIED);
        reject(() -> speech(spy, "字".repeat(61)), ErrorCode.PARAM_INVALID);
        speech(spy, "需要 bad 描述");
        assertThat(stage(viewer).at("/players/0/speech").asText()).isEqualTo("需要 *** 描述");

        completeSpeeches(game);
        assertThat(deadline(viewer)).isEqualTo(clock.now + 20_000);
        reject(() -> vote(spy, spy), ErrorCode.GAME_ACTION_DENIED);
        vote(spy, eliminated);
        assertThat(stage(viewer).at("/players/0/voted").asBoolean()).isTrue();
        assertThat(stage(viewer).has("votes")).isFalse();
        assertThat(viewer.countEvent("UNDERCOVER_VOTES_REVEALED")).isZero();

        vote(civilian, eliminated);
        vote(eliminated, null);
        vote(game.player(3), eliminated);
        assertThat(viewer.event("UNDERCOVER_VOTES_REVEALED").path("voteCounts").path(eliminated.id()).asInt())
                .isEqualTo(3);
        JsonNode out = viewer.event("UNDERCOVER_PLAYER_ELIMINATED");
        assertThat(out.path("role").asText()).isEqualTo("CIVILIAN");
        assertThat(out.toString()).doesNotContain("雪松", "银杏");
        assertThat(viewer.count("MATCH_SETTLED")).isZero();
        assertThat(stage(viewer).path("currentSpeakerSeat").asInt()).isEqualTo(1);

        eliminated.chat("淘汰席讨论");
        viewer.chat("观战讨论");
        assertThat(eliminated.latest("CHAT_MESSAGE").path("channel").asText()).isEqualTo("SPECTATOR");
        assertThat(viewer.count("CHAT_MESSAGE")).isEqualTo(2);
        assertThat(spy.count("CHAT_MESSAGE")).isZero();
        assertThat(civilian.count("CHAT_MESSAGE")).isZero();
        reject(() -> vote(eliminated, civilian), ErrorCode.ROOM_STATE_INVALID);
        eliminated.reconnect();
        assertThat(eliminated.snapshot().path("myWord").asText()).isEmpty();
        assertThat(eliminated.snapshot().has("hasWord")).isFalse();
        assertThat(eliminated.latest("ROOM_SNAPSHOT").path("recentMessages").findValuesAsText("content"))
                .containsExactly("淘汰席讨论", "观战讨论");
        spy.sync(game.roomCode());
        assertThat(spy.latest("ROOM_SNAPSHOT").path("recentMessages")).isEmpty();
    }

    @Test
    void 台下投票规则和PK辩解超时按座号推进() {
        Game game = undercover(4, false);
        game.start();
        timers.advanceBy(10_000);
        completeSpeeches(game);
        vote(game.player(0), game.player(1));
        vote(game.player(1), game.player(0));
        vote(game.player(2), null);
        vote(game.player(3), null);

        assertThat(phase(game.viewer())).isEqualTo("PK_SPEAKING");
        assertThat(stage(game.viewer()).path("currentSpeakerSeat").asInt()).isZero();
        assertThat(deadline(game.viewer())).isEqualTo(clock.now + 25_000);
        timers.advanceBy(25_000);
        assertThat(stage(game.viewer()).at("/players/0/pkSpeech").asText()).isEqualTo("（超时未发言）");
        assertThat(stage(game.viewer()).path("currentSpeakerSeat").asInt()).isOne();
        assertThat(deadline(game.viewer())).isEqualTo(clock.now + 25_000);
        speech(game.player(1), "再解释");
        assertThat(phase(game.viewer())).isEqualTo("PK_VOTING");
        assertThat(deadline(game.viewer())).isEqualTo(clock.now + 15_000);
        reject(() -> vote(game.player(0), game.player(1)), ErrorCode.GAME_ACTION_DENIED);
        reject(() -> vote(game.player(2), game.player(3)), ErrorCode.GAME_ACTION_DENIED);
        vote(game.player(2), game.player(0));
        vote(game.player(3), game.player(1));
        assertThat(stage(game.viewer()).path("consecutivePeaceRounds").asInt()).isOne();
        assertThat(stage(game.viewer()).path("currentSpeakerSeat").asInt()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PK_SPEAKING", "PK_VOTING"})
    void 两人PK中候选人判离后开启下一轮并按新截止时间推进(String pkPhase) {
        Game game = undercover(4, false);
        Client viewer = game.viewer();
        Client departing = game.player(1);
        game.start();
        timers.advanceBy(10_000);
        completeSpeeches(game);
        vote(game.player(0), null);
        vote(departing, game.player(2));
        vote(game.player(2), departing);
        vote(game.player(3), null);
        if ("PK_VOTING".equals(pkPhase)) {
            completeSpeeches(game);
        }
        assertThat(phase(viewer)).isEqualTo(pkPhase);
        assertThat(stage(viewer).path("pkCandidateActorIds")).hasSize(2);
        long oldDeadline = deadline(viewer);
        long oldEpoch = stage(viewer).path("phaseEpoch").asLong();

        departing.send("ROOM_LEAVE", departing.empty());
        JsonNode elimination = viewer.event("UNDERCOVER_PLAYER_ELIMINATED");
        assertThat(elimination.path("actorId").asText()).isEqualTo(departing.id());
        assertThat(elimination.path("forfeit").asBoolean()).isTrue();
        assertThat(phase(viewer)).isEqualTo("SPEAKING");
        assertThat(stage(viewer).path("roundNo").asInt()).isEqualTo(2);
        assertThat(stage(viewer).path("pkCandidateActorIds")).isEmpty();
        assertThat(stage(viewer).path("phaseEpoch").asLong()).isGreaterThan(oldEpoch);

        long newDeadline = clock.now + 45_000;
        timers.advanceBy(oldDeadline - clock.now);
        assertThat(stage(viewer).path("currentSpeakerSeat").asInt()).isEqualTo(2);
        assertThat(deadline(viewer)).isEqualTo(newDeadline);
        timers.advanceBy(newDeadline - clock.now);
        assertThat(stage(viewer).at("/players/2/speech").asText()).isEqualTo("（超时未发言）");
        assertThat(stage(viewer).path("currentSpeakerSeat").asInt()).isEqualTo(3);
        timers.advanceBy(90_000);
        assertThat(phase(viewer)).isEqualTo("VOTING");
        assertThat(deadline(viewer)).isEqualTo(clock.now + 20_000);
    }

    @Test
    void 全员PK可互投且连续三个平安轮只结算一次无效局() {
        Game game = undercover(3, false);
        game.start();
        timers.advanceBy(10_000);
        completeSpeeches(game);
        for (int voter = 0; voter < 3; voter++) {
            vote(game.player(voter), game.player((voter + 1) % 3));
        }
        completeSpeeches(game);
        assertThat(stage(game.viewer()).path("eligibleVoterActorIds")).hasSize(3);
        reject(() -> vote(game.player(0), game.player(0)), ErrorCode.GAME_ACTION_DENIED);
        vote(game.player(0), game.player(1));
        vote(game.player(1), game.player(2));
        vote(game.player(2), game.player(0));
        assertThat(stage(game.viewer()).path("consecutivePeaceRounds").asInt()).isOne();

        completeSpeeches(game);
        timers.advanceBy(20_000);
        assertThat(stage(game.viewer()).path("consecutivePeaceRounds").asInt()).isEqualTo(2);
        completeSpeeches(game);
        game.players().forEach(player -> vote(player, null));

        JsonNode result = game.viewer().latest("MATCH_SETTLED");
        assertThat(result.path("endType").asText()).isEqualTo("INVALID");
        assertThat(result.path("isValidMatch").asBoolean()).isFalse();
        assertThat(result.path("civilianWord").asText()).isEqualTo("雪松");
        assertThat(result.path("undercoverWord").asText()).isEqualTo("银杏");
        assertThat(result.path("standings")).hasSize(game.players().size());
        assertThat(values(result.path("standings")).map(player -> player.path("outcome").asText()).toList())
                .containsOnly("DNF");
        assertThat(settled).isEmpty();
        timers.advanceBy(180_000);
        assertThat(game.viewer().count("MATCH_SETTLED")).isEqualTo(1);
        assertThat(settled).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "0,1,CIVILIAN,2,3",
            "1,2,UNDERCOVER,0,-1",
            "0,2,BLANK,1,-1",
            "2,3,UNDERCOVER+BLANK,0,1"
    })
    void 白板四类阵营胜负仅在终局揭晓(
            int firstOut,
            int secondOut,
            String factions,
            int firstWinner,
            int secondWinner
    ) {
        Game game = undercover(4, true);
        game.start();
        JsonNode blank = game.player(1).event("UNDERCOVER_WORD_DEALT");
        assertThat(blank.path("myWord").asText()).isEmpty();
        assertThat(blank.path("hasWord").asBoolean()).isFalse();
        assertThat(blank.has("role")).isFalse();
        timers.advanceBy(10_000);
        voteOut(game, firstOut);
        assertThat(game.viewer().count("MATCH_SETTLED")).isZero();
        voteOut(game, secondOut);

        JsonNode result = game.viewer().latest("MATCH_SETTLED");
        assertThat(result.path("isValidMatch").asBoolean()).isTrue();
        assertThat(result.path("standings")).hasSize(4);
        assertThat(values(result.path("winningFactions")).map(JsonNode::asText).toList())
                .containsExactly(factions.split("\\+"));
        for (int seat = 0; seat < 4; seat++) {
            String expected = seat == firstWinner || seat == secondWinner ? "WIN" : "LOSE";
            assertThat(result.path("outcomeByActor").path(game.player(seat).id()).asText()).isEqualTo(expected);
        }
        assertThat(settled).singleElement().satisfies(event -> {
            assertThat(event.result().summary().path("civilianWord").asText()).isEqualTo("雪松");
            assertThat(event.result().results()).allSatisfy(player -> assertThat(player.inGameRole()).isNotBlank());
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void 被误投平民离房或宽限超期只淘汰一次且仍随阵营获胜(boolean graceTimeout) {
        Game game = undercover(6, true);
        Client eliminated = game.player(2);
        Client forfeit = game.player(3);
        Client viewer = game.viewer();
        game.start();
        timers.advanceBy(10_000);
        voteOut(game, 2);
        assertThat(viewer.event("UNDERCOVER_PLAYER_ELIMINATED").path("actorId").asText())
                .isEqualTo(eliminated.id());

        if (graceTimeout) {
            eliminated.drop();
            assertThat(viewer.latest("ROOM_PLAYER_OFFLINE").path("graceDeadlineTs").asLong())
                    .isEqualTo(clock.now + 45_000);
            timers.advanceBy(45_000);
        } else {
            eliminated.send("ROOM_LEAVE", eliminated.empty());
        }
        JsonNode roomUpdate = viewer.latest("ROOM_STATE_CHANGED");
        assertThat(roomUpdate.path("state").asText()).isEqualTo("PLAYING");
        assertThat(roomUpdate.path("reason").asText()).isEqualTo("MEMBER_LEFT");
        assertThat(values(roomUpdate.path("seats")).map(seat -> seat.path("actorId").asText()).toList())
                .doesNotContain(eliminated.id());
        Stream.concat(game.players().stream(), Stream.of(viewer)).forEach(member ->
                assertThat(member.countEvent("UNDERCOVER_PLAYER_ELIMINATED")).as("接收者 %s", member.id()).isOne());

        forfeit.send("ROOM_LEAVE", forfeit.empty());
        voteOut(game, 0);
        voteOut(game, 1);

        JsonNode result = viewer.latest("MATCH_SETTLED");
        assertThat(values(result.path("winningFactions")).map(JsonNode::asText).toList()).containsExactly("CIVILIAN");
        assertThat(result.path("outcomeByActor").path(eliminated.id()).asText()).isEqualTo("WIN");
        assertThat(result.path("outcomeByActor").path(forfeit.id()).asText()).isEqualTo("LOSE");
        assertThat(settled).singleElement().satisfies(event -> {
            assertThat(event.result().results()).filteredOn(player -> player.seatNo() == 2)
                    .singleElement().satisfies(player -> {
                        assertThat(player.outcome()).isEqualTo(MatchSettledEvent.Outcome.WIN);
                        assertThat(player.forfeit()).isFalse();
                    });
            assertThat(event.result().results()).filteredOn(player -> player.seatNo() == 3)
                    .singleElement().satisfies(player -> assertThat(player.forfeit()).isTrue());
        });
    }

    @Test
    void 卧底开局复核禁言且阶段更换后按原宽限时间判离及推进() {
        Game game = undercover(5, false);
        Client quitter = game.player(1);
        Client muted = game.player(2);
        Client viewer = game.viewer();
        game.player(4).mute(true);
        reject(game::start, ErrorCode.USER_MUTED);
        verifyNoInteractions(sequence);
        game.player(4).mute(false);
        game.start();
        timers.advanceBy(10_000);

        long originalTurn = deadline(viewer);
        quitter.drop();
        timers.advanceBy(5000);
        quitter.reconnect();
        assertThat(quitter.snapshot().at("/stage/deadlineTs").asLong()).isEqualTo(originalTurn);
        assertThat(quitter.snapshot().path("myWord").asText()).isEqualTo("雪松");

        quitter.drop();
        long expires = clock.now + 45_000;
        timers.advanceBy(5000);
        speech(game.player(0), "开始轮换");
        assertThat(stage(viewer).path("currentSpeakerSeat").asInt()).isOne();
        timers.advanceBy(expires - clock.now);
        assertThat(viewer.event("UNDERCOVER_PLAYER_ELIMINATED").path("reason").asText()).isEqualTo("GRACE_TIMEOUT");
        assertThat(stage(viewer).path("currentSpeakerSeat").asInt()).isEqualTo(2);
        assertThat(deadline(viewer)).isEqualTo(expires + 45_000);

        completeSpeeches(game);
        vote(game.player(0), muted);
        vote(game.player(3), game.player(0));
        vote(game.player(4), game.player(0));
        muted.mute(true);
        assertThat(muted.latest("ROOM_STATE_CHANGED").path("reason").asText()).isEqualTo("LEFT");
        JsonNode votes = viewer.event("UNDERCOVER_VOTES_REVEALED").path("votes");
        assertThat(votes.get(0).path("target").isNull()).isTrue();
        JsonNode result = viewer.latest("MATCH_SETTLED");
        assertThat(result.path("outcomeByActor").path(muted.id()).asText()).isEqualTo("LOSE");
        assertThat(result.path("outcomeByActor").path(quitter.id()).asText()).isEqualTo("LOSE");
        assertThat(result.path("winningFactions").get(0).asText()).isEqualTo("CIVILIAN");
        timers.advanceBy(60_000);
        assertThat(settled).hasSize(1);
    }

    @Test
    void 词库不足与不满足实际开局人数的白板配置拒绝开局() {
        Game game = undercover(4, true);
        stock = List.of();
        reject(game::start, ErrorCode.WORD_STOCK_INSUFFICIENT);
        verifyNoInteractions(sequence);

        ObjectNode blank = json.createObjectNode().put("enableBlankRole", true);
        Game understaffed = game(
                GameCode.UNDERCOVER,
                3,
                4,
                blank
        );
        reject(understaffed::start, ErrorCode.PARAM_INVALID);
        verifyNoInteractions(sequence);
    }

    @Test
    void 生产关闭夹具后建房和规则修改均拒绝该字段() {
        RoomRules production = new RoomRules(
                filter,
                json,
                false
        );
        for (GameCode code : List.of(GameCode.UNDERCOVER, GameCode.MINESWEEPER)) {
            var game = catalogRow(code);
            ObjectNode config = json.createObjectNode();
            config.putObject("testFixture").put("seed", 999);
            reject(() -> production.create(game, roomInput(code, game.maxPlayers(), config)), ErrorCode.PARAM_INVALID);

            Game waiting = game(
                    code,
                    game.minPlayers(),
                    game.maxPlayers(),
                    json.createObjectNode()
            );
            RoomContext context = pool.require(waiting.roomCode());
            context.lock.lock();
            try {
                ObjectNode update = json.createObjectNode().set("ruleConfig", config);
                reject(() -> production.update(context, update), ErrorCode.PARAM_INVALID);
                assertThat(context.testFixture().isMissingNode()).isTrue();
            } finally {
                context.lock.unlock();
            }
        }
    }

    @Test
    void 卧底引擎关闭夹具时跳过房间的固定座位配置() {
        assertEngineSkipsFixture(undercover(4, false), new UndercoverEngine(
                () -> stock,
                filter,
                false
        ));
    }

    @Test
    void 扫雷引擎关闭夹具时跳过房间的固定雷图配置() {
        assertEngineSkipsFixture(mines(2), new MinesweeperEngine(json, false));
    }

    @Test
    void 扫雷首击仅保护本人并按三百毫秒合并广播随后五雷锁盘() {
        Game game = mines(2);
        game.start();
        Client alpha = game.player(0);
        Client beta = game.player(1);
        Client viewer = game.viewer();
        assertThat(viewer.snapshot().has("myBoard")).isFalse();
        assertThat(viewer.snapshot().toString()).doesNotContain("seed", "startX", "cells");
        assertThat(alpha.snapshot().path("deadlineTs").asLong()).isEqualTo(clock.now + 180_000);

        click(
                alpha,
                "TOGGLE_FLAG",
                8,
                8
        );
        reject(() -> reveal(alpha, 8, 8), ErrorCode.GAME_ACTION_DENIED);
        timers.advanceBy(100);
        reveal(
                alpha,
                0,
                0
        );
        JsonNode protection = alpha.event("MINESWEEPER_CELLS_CHANGED");
        assertThat(protection.path("protectionTriggered").asBoolean()).isTrue();
        assertThat(protection.at("/changedCells/0/state").asText()).isEqualTo("FLAGGED");
        assertThat(protection.at("/progress/mineHits").asInt()).isZero();
        assertThat(cell(beta.sync(game.roomCode()), 0, 0)).isEqualTo("HIDDEN");
        assertThat(viewer.countEvent("MINESWEEPER_CELLS_CHANGED")).isZero();
        assertThat(viewer.countEvent("MINESWEEPER_PROGRESS")).isEqualTo(1);
        timers.advanceBy(199);
        assertThat(viewer.countEvent("MINESWEEPER_PROGRESS")).isEqualTo(1);
        timers.advanceBy(1);
        JsonNode progress = viewer.event("MINESWEEPER_PROGRESS");
        assertThat(viewer.countEvent("MINESWEEPER_PROGRESS")).isEqualTo(2);
        assertThat(progress.path("remainingMines").asInt()).isEqualTo(8);
        assertThat(progress.toString()).doesNotContain("seed", "changedCells", "\"x\"", "\"y\"");

        click(
                alpha,
                "TOGGLE_FLAG",
                0,
                0
        );
        for (int x = 0; x < 5; x++) {
            reveal(
                    alpha,
                    x,
                    0
            );
            JsonNode hit = alpha.event("MINESWEEPER_CELLS_CHANGED");
            assertThat(hit.at("/changedCells/0/state").asText()).isEqualTo("EXPLODED_LOCKED");
            assertThat(hit.at("/progress/mineHits").asInt()).isEqualTo(x + 1);
            if (x < 4) {
                assertThat(hit.at("/progress/freezeUntilTs").asLong()).isEqualTo(clock.now + 3000);
                timers.advanceBy(2999);
                reject(() -> reveal(alpha, 4, 4), ErrorCode.GAME_ACTION_DENIED);
                timers.advanceBy(1);
            }
        }
        assertThat(alpha.event("MINESWEEPER_CELLS_CHANGED").at("/progress/status").asText()).isEqualTo("DNF");
        reject(() -> reveal(alpha, 4, 4), ErrorCode.GAME_ACTION_DENIED);
        reveal(
                beta,
                0,
                0
        );
        assertThat(beta.event("MINESWEEPER_CELLS_CHANGED").path("protectionTriggered").asBoolean()).isTrue();
    }

    @Test
    void 数字格快捷展开支持BFS及已锁爆雷计数() {
        Game game = mines(2);
        game.start();
        Client player = game.player(0);
        reveal(
                player,
                4,
                1
        );
        assertThat(player.event("MINESWEEPER_CELLS_CHANGED").at("/changedCells/0/number").asInt()).isEqualTo(3);
        reject(() -> click(player, "CHORD", 4, 1), ErrorCode.GAME_ACTION_DENIED);
        reveal(
                player,
                3,
                0
        );
        timers.advanceBy(3000);
        for (int x : List.of(4, 5)) {
            click(
                    player,
                    "TOGGLE_FLAG",
                    x,
                    0
            );
        }
        click(
                player,
                "CHORD",
                4,
                1
        );
        JsonNode chord = player.event("MINESWEEPER_CELLS_CHANGED");
        assertThat(chord.path("changedCells").size()).isGreaterThan(8);
        assertThat(chord.at("/progress/revealedSafeCount").asInt()).isEqualTo(71);
        assertThat(chord.at("/progress/mineHits").asInt()).isOne();
        assertThat(chord.at("/progress/status").asText()).isEqualTo("FINISHED");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 4})
    void 快捷开格因错旗触雷时冻结三秒或在第五雷立即锁盘(int previousHits) {
        Game game = mines(2);
        Client player = game.player(0);
        game.start();
        reveal(
                player,
                4,
                1
        );
        for (int x : List.of(0, 1, 2, 6).subList(0, previousHits)) {
            reveal(
                    player,
                    x,
                    0
            );
            timers.advanceBy(3_000);
        }
        for (int x : List.of(3, 4)) {
            click(
                    player,
                    "TOGGLE_FLAG",
                    x,
                    0
            );
        }
        // 用一个安全格凑足数字格的三面旗，右上方的雷仍未标记。
        Runnable toggleWrongFlag = () -> click(
                player,
                "TOGGLE_FLAG",
                3,
                2
        );
        toggleWrongFlag.run();
        click(
                player,
                "CHORD",
                4,
                1
        );

        JsonNode hit = player.event("MINESWEEPER_CELLS_CHANGED");
        assertThat(hit.path("protectionTriggered").asBoolean()).isFalse();
        assertThat(values(hit.path("changedCells"))
                .filter(cell -> cell.path("x").asInt() == 5 && cell.path("y").asInt() == 0)
                .map(cell -> cell.path("state").asText())
                .toList()).containsExactly("EXPLODED_LOCKED");
        assertThat(hit.at("/progress/mineHits").asInt()).isEqualTo(previousHits + 1);
        if (previousHits == 4) {
            assertThat(hit.at("/progress/status").asText()).isEqualTo("DNF");
            reject(toggleWrongFlag, ErrorCode.GAME_ACTION_DENIED);
            timers.advanceBy(3_000);
            reject(toggleWrongFlag, ErrorCode.GAME_ACTION_DENIED);
            return;
        }

        assertThat(hit.at("/progress/status").asText()).isEqualTo("FROZEN");
        assertThat(hit.at("/progress/freezeUntilTs").asLong()).isEqualTo(clock.now + 3_000);
        timers.advanceBy(2_999);
        reject(toggleWrongFlag, ErrorCode.GAME_ACTION_DENIED);
        timers.advanceBy(1);
        toggleWrongFlag.run();
        assertThat(player.event("MINESWEEPER_CELLS_CHANGED").at("/progress/status").asText()).isEqualTo("RACING");
    }

    @Test
    void 首位完赛缩时且严格按用时踩雷进度排名并输出配速() {
        Game game = mines(4);
        long started = clock.now;
        game.start();
        Client alpha = game.player(0);
        Client beta = game.player(1);
        Client gamma = game.player(2);
        Client viewer = game.viewer();

        reveal(
                alpha,
                4,
                1
        );
        timers.advanceBy(6000);
        reveal(
                alpha,
                0,
                0
        );
        reveal(
                gamma,
                4,
                1
        );
        timers.advanceBy(14_000);
        reveal(
                alpha,
                4,
                4
        );
        assertThat(viewer.event("MINESWEEPER_FINAL_COUNTDOWN").path("deadlineTs").asLong())
                .isEqualTo(started + 80_000);
        timers.advanceBy(15_000);
        reveal(
                beta,
                4,
                4
        );
        timers.advanceBy(45_000);

        JsonNode result = viewer.latest("MATCH_SETTLED");
        JsonNode standings = result.path("standings");
        assertThat(standings.get(0).path("actorId").asText()).isEqualTo(beta.id());
        assertThat(standings.get(1).path("actorId").asText()).isEqualTo(alpha.id());
        assertThat(standings.get(0).path("durationScoreMs").asInt()).isEqualTo(35_000);
        assertThat(standings.get(1).path("durationScoreMs").asInt()).isEqualTo(35_000);
        assertThat(standings.get(1).path("actualFinishMs").asInt()).isEqualTo(20_000);
        assertThat(standings.get(2).path("actorId").asText()).isEqualTo(gamma.id());
        assertThat(standings.get(2).path("outcome").asText()).isEqualTo("DNF");
        assertThat(standings.get(2).has("durationScoreMs")).isFalse();

        JsonNode pace = result.at("/paceComparison/1");
        assertThat(pace.path("penaltyMs").asInt()).isEqualTo(15_000);
        assertThat(pace.at("/milestones/25").asInt()).isEqualTo(20_000);
        assertThat(pace.at("/milestones/100").asInt()).isEqualTo(20_000);
        assertThat(pace.path("milestones")).hasSize(4);
        assertThat(pace.path("hitTimestampsMs").get(0).asInt()).isEqualTo(6000);
        assertThat(values(pace.path("samples")).map(node -> node.path("elapsedMs").asInt()).toList())
                .containsExactly(0, 5000, 6000, 10_000, 15_000, 20_000);
        assertThat(result.path("paceComparison").toString()).doesNotContain("seed", "cells", "\"x\"", "\"y\"");
        assertThat(settled).singleElement().satisfies(event ->
                assertThat(event.result().results().get(1).paceSamples().path("milestones")).hasSize(4));
    }

    @Test
    void 同分完赛并列且DNF同进度按踩雷升序未完赛不计胜() {
        Game game = mines(4);
        game.start();
        Client first = game.player(0);
        Client second = game.player(1);
        Client third = game.player(2);
        Client fourth = game.player(3);
        for (Client racer : List.of(third, fourth)) {
            reveal(
                    racer,
                    4,
                    1
            );
        }
        reveal(
                third,
                0,
                0
        );
        timers.advanceBy(10_000);
        for (Client racer : List.of(first, second)) {
            reveal(
                    racer,
                    4,
                    4
            );
        }
        timers.advanceBy(60_000);

        JsonNode standings = game.viewer().latest("MATCH_SETTLED").path("standings");
        assertThat(values(standings).map(node -> node.path("rankNo").asInt()).toList())
                .containsExactly(1, 1, 3, 4);
        assertThat(values(standings).map(node -> node.path("actorId").asText()).toList())
                .containsExactly(first.id(), second.id(), fourth.id(), third.id());
        assertThat(standings.get(0).path("outcome").asText()).isEqualTo("WIN");
        assertThat(standings.get(1).path("outcome").asText()).isEqualTo("WIN");

        Game stalled = mines(2);
        stalled.start();
        timers.advanceBy(180_000);
        JsonNode noFinish = stalled.viewer().latest("MATCH_SETTLED");
        assertThat(noFinish.path("winnerActorId").isNull()).isTrue();
        assertThat(values(noFinish.path("standings")).map(node -> node.path("rankNo").asInt()).toList())
                .containsExactly(1, 1);
        assertThat(values(noFinish.path("standings")).map(node -> node.path("outcome").asText()).toList())
                .containsOnly("DNF");
    }

    @Test
    void 扫雷宽限内恢复个人盘及原局时超期判离保留先前完赛成绩() {
        Game game = mines(3);
        game.start();
        long deadline = game.player(0).snapshot().path("deadlineTs").asLong();
        Client dropped = game.player(1);
        reveal(
                dropped,
                4,
                1
        );
        dropped.drop();
        timers.advanceBy(44_000);
        dropped.reconnect();
        assertThat(dropped.snapshot().path("deadlineTs").asLong()).isEqualTo(deadline);
        assertThat(cell(dropped.snapshot(), 4, 1)).isEqualTo("REVEALED_SAFE");
        timers.advanceBy(2000);
        assertThat(game.viewer().count("MATCH_SETTLED")).isZero();

        reveal(
                game.player(0),
                4,
                4
        );
        game.player(0).drop();
        dropped.drop();
        timers.advanceBy(45_000);
        JsonNode middle = game.viewer().event("MINESWEEPER_PROGRESS");
        assertThat(middle.path("actorId").asText()).isEqualTo(dropped.id());
        assertThat(middle.path("status").asText()).isEqualTo("DNF");
        assertThat(game.viewer().count("MATCH_SETTLED")).isZero();
        timers.advanceBy(15_000);
        JsonNode result = game.viewer().latest("MATCH_SETTLED");
        assertThat(result.path("winnerActorId").asText()).isEqualTo(game.player(0).id());
        assertThat(result.at("/standings/0/forfeit").asBoolean()).isFalse();
        assertThat(result.at("/standings/1/forfeit").asBoolean()).isTrue();
        timers.advanceBy(180_000);
        assertThat(game.viewer().count("MATCH_SETTLED")).isEqualTo(1);
    }

    @Test
    void 扫雷对局中途观战进入与三百毫秒进度刷新交错时同步快照正常且严格脱敏() {
        Game game = mines(2);
        long startedAt = clock.now;
        game.start();
        Client alpha = game.player(0);
        Client beta = game.player(1);

        // 先翻开数字格消耗首击保护并触发首次立即广播，随后在 300ms 窗口内踩雷产生待刷新进度与冻结态。
        reveal(
                alpha,
                4,
                1
        );
        timers.advanceBy(100);
        reveal(
                alpha,
                1,
                0
        );
        long expectedFreezeUntil = clock.now + 3_000;
        timers.advanceBy(50);

        Client lateViewer = new Client();
        lateViewer.join(game.roomCode(), true);

        JsonNode initialRoomFrame = lateViewer.frames.stream()
                .filter(frame -> "ROOM_SNAPSHOT".equals(frame.path("type").asText()))
                .findFirst()
                .orElseThrow();
        JsonNode initialGameFrame = lateViewer.frames.stream()
                .filter(frame -> "GAME_SNAPSHOT".equals(frame.path("type").asText()))
                .findFirst()
                .orElseThrow();
        assertThat(initialRoomFrame.at("/data/state").asText()).isEqualTo("PLAYING");
        assertThat(initialRoomFrame.at("/data/matchNo").asText()).isNotBlank();
        assertThat(initialGameFrame.path("seq").asLong()).isGreaterThan(initialRoomFrame.path("seq").asLong());

        JsonNode initialSnap = initialGameFrame.path("data");
        assertThat(initialSnap.path("difficulty").asText()).isEqualTo("BEGINNER");
        assertThat(initialSnap.path("rows").asInt()).isEqualTo(9);
        assertThat(initialSnap.path("cols").asInt()).isEqualTo(9);
        assertThat(initialSnap.path("deadlineTs").asLong()).isEqualTo(startedAt + 180_000);
        assertThat(initialSnap.has("myBoard")).isFalse();
        assertThat(initialSnap.toString()).doesNotContain("seed", "startX", "startY", "cells", "changedCells");

        JsonNode alphaProgress = values(initialSnap.path("progress"))
                .filter(item -> alpha.id().equals(item.path("actorId").asText()))
                .findFirst()
                .orElseThrow();
        assertThat(alphaProgress.path("revealedSafeCount").asInt()).isOne();
        assertThat(alphaProgress.path("totalSafeCount").asInt()).isEqualTo(71);
        assertThat(alphaProgress.path("mineHits").asInt()).isOne();
        assertThat(alphaProgress.path("status").asText()).isEqualTo("FROZEN");
        assertThat(alphaProgress.path("freezeUntilTs").asLong()).isEqualTo(expectedFreezeUntil);

        // 推进至 300ms 窗口到期触发公开进度广播，再构造新一轮 300ms 合并窗口并与 ROOM_SYNC 穿插。
        timers.advanceBy(150);
        assertThat(lateViewer.countEvent("MINESWEEPER_PROGRESS")).isOne();

        reveal(
                beta,
                5,
                1
        );
        assertThat(lateViewer.countEvent("MINESWEEPER_PROGRESS")).isEqualTo(2);
        timers.advanceBy(120);
        click(
                beta,
                "TOGGLE_FLAG",
                6,
                0
        );

        JsonNode syncedSnap = lateViewer.sync(game.roomCode());
        assertThat(syncedSnap.has("myBoard")).isFalse();
        assertThat(syncedSnap.toString()).doesNotContain("seed", "startX", "startY", "cells", "changedCells");
        JsonNode betaSynced = values(syncedSnap.path("progress"))
                .filter(item -> beta.id().equals(item.path("actorId").asText()))
                .findFirst()
                .orElseThrow();
        assertThat(betaSynced.path("revealedSafeCount").asInt()).isOne();
        assertThat(betaSynced.path("remainingMines").asInt()).isEqualTo(9);

        timers.advanceBy(180);
        assertThat(lateViewer.countEvent("MINESWEEPER_PROGRESS")).isEqualTo(3);
        JsonNode flushedProgress = lateViewer.event("MINESWEEPER_PROGRESS");
        assertThat(flushedProgress.path("actorId").asText()).isEqualTo(beta.id());
        assertThat(flushedProgress.path("remainingMines").asInt()).isEqualTo(9);
        assertThat(flushedProgress.toString()).doesNotContain("seed", "changedCells", "\"x\"", "\"y\"");

        timers.advanceBy(expectedFreezeUntil - clock.now);
        JsonNode thawedProgress = lateViewer.event("MINESWEEPER_PROGRESS");
        assertThat(thawedProgress.path("actorId").asText()).isEqualTo(alpha.id());
        assertThat(thawedProgress.path("status").asText()).isEqualTo("RACING");
        assertThat(thawedProgress.path("freezeUntilTs").isNull()).isTrue();
        assertThat(lateViewer.countEvent("MINESWEEPER_CELLS_CHANGED")).isZero();
    }

    private Game undercover(int count, boolean blankRole) {
        ObjectNode config = json.createObjectNode().put("enableBlankRole", blankRole);
        ObjectNode fixture = config.putObject("testFixture")
                .put("wordA", "雪松")
                .put("wordB", "银杏")
                .put("swapWords", false)
                .put("firstSpeakerSeat", 0);
        fixture.putArray("undercoverSeatNos").add(0);
        if (blankRole) {
            fixture.put("blankSeatNo", 1);
        }
        return game(
                GameCode.UNDERCOVER,
                count,
                count,
                config
        );
    }

    private Game mines(int count) {
        ObjectNode config = json.createObjectNode().put("difficulty", "BEGINNER");
        var mines = config.putObject("testFixture").put("startX", 4).put("startY", 4).putArray("mines");
        for (int x = 0; x < 9; x++) {
            mines.addArray().add(x).add(0);
        }
        mines.addArray().add(0).add(1);
        return game(
                GameCode.MINESWEEPER,
                count,
                count,
                config
        );
    }

    private void assertEngineSkipsFixture(Game game, GameEngine engine) {
        // 先用开启夹具的房间完成开局，再以关闭夹具的引擎检查同一份真实配置。
        game.start();
        RoomContext context = pool.require(game.roomCode());
        context.lock.lock();
        try {
            assertThat(context.testFixture().isObject()).isTrue();
            RoomContext guardedRoom = spy(context);
            engine.verifyStart(guardedRoom);
            assertThat(engine.initMatch(guardedRoom, context.match()).gameState()).isNotNull();
            verify(guardedRoom, never()).testFixture();
        } finally {
            context.lock.unlock();
        }
    }

    private Game game(
            GameCode code,
            int seated,
            int max,
            ObjectNode config
    ) {
        when(catalog.requireOpen(code)).thenReturn(catalogRow(code));
        List<Client> players = IntStream.range(0, seated).mapToObj(seat -> new Client()).toList();
        String roomCode = sessions.withActive(players.getFirst().principal, entry ->
                rooms.create(entry, roomInput(code, max, config)).roomCode());

        for (Client player : players.subList(1, players.size())) {
            player.join(roomCode, false);
            player.send("ROOM_READY_SET", json.createObjectNode().put("ready", true));
        }
        Client viewer = new Client();
        viewer.join(roomCode, true);
        return new Game(
                roomCode,
                players,
                viewer
        );
    }

    private ObjectNode roomInput(
            GameCode code,
            int max,
            ObjectNode config
    ) {
        return json.createObjectNode()
                .put("gameCode", code.name())
                .put("roomName", "阶段四联测")
                .put("maxPlayers", max)
                .set("ruleConfig", config);
    }

    private GameCatalog.Game catalogRow(GameCode code) {
        boolean mystery = code == GameCode.UNDERCOVER;
        return new GameCatalog.Game(
                code,
                code.name(),
                mystery ? 3 : 2,
                mystery ? 6 : 4,
                GameCatalog.Status.OPEN,
                json.createObjectNode(),
                null,
                null
        );
    }

    private void completeSpeeches(Game game) {
        while (phase(game.viewer()).endsWith("SPEAKING")) {
            int seat = stage(game.viewer()).path("currentSpeakerSeat").asInt();
            speech(game.player(seat), "轮流讨论");
        }
    }

    private void voteOut(Game game, int seat) {
        completeSpeeches(game);
        Client target = game.player(seat);
        for (Client player : game.players()) {
            boolean eligible = values(stage(game.viewer()).path("eligibleVoterActorIds"))
                    .map(JsonNode::asText).anyMatch(player.id()::equals);
            if (eligible) {
                vote(player, player == target ? null : target);
            }
        }
    }

    private void speech(Client client, String content) {
        client.command("SUBMIT_SPEECH", json.createObjectNode().put("content", content));
    }

    private void vote(Client client, Client target) {
        ObjectNode ballot = json.createObjectNode().put("targetActorId", target == null ? null : target.id());
        client.command("SUBMIT_VOTE", ballot);
    }

    private void reveal(
            Client client,
            int x,
            int y
    ) {
        click(
                client,
                "REVEAL",
                x,
                y
        );
    }

    private void click(
            Client client,
            String command,
            int x,
            int y
    ) {
        client.command(command, json.createObjectNode().put("x", x).put("y", y));
    }

    private String cell(
            JsonNode snapshot,
            int x,
            int y
    ) {
        return snapshot.path("myBoard").path("cells").path(y).path(x).path("state").asText();
    }

    private JsonNode stage(Client client) {
        return client.event("UNDERCOVER_STAGE_UPDATED").path("stage");
    }

    private String phase(Client client) {
        return stage(client).path("phase").asText();
    }

    private long deadline(Client client) {
        return stage(client).path("deadlineTs").asLong();
    }

    private void reject(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BizException.class, error ->
                assertThat(error.getErrorCode()).isEqualTo(code));
    }

    private Stream<JsonNode> values(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    private record Game(
            String roomCode,
            List<Client> players,
            Client viewer
    ) {

        Client player(int seat) {
            return players.get(seat);
        }

        void start() {
            player(0).send("ROOM_START_GAME", player(0).empty());
        }
    }

    private final class Client {

        private final ActorPrincipal principal;
        private final List<JsonNode> frames = new ArrayList<>();
        private Connection connection;

        private Client() {
            long id = nextUser++;
            principal = new ActorPrincipal(
                    "U_" + id,
                    id,
                    Role.USER,
                    "test-generation-" + id,
                    clock.now + 86_400_000,
                    "玩家" + id,
                    "avatar_01",
                    null
            );
            lifecycle.openAccount(principal);
            reconnect();
        }

        String id() {
            return principal.actorId();
        }

        ObjectNode empty() {
            return json.createObjectNode();
        }

        void join(String roomCode, boolean spectator) {
            sessions.withActive(principal, entry -> rooms.join(
                    entry,
                    roomCode,
                    null,
                    "127.0.0.1",
                    spectator
            ));
        }

        void reconnect() {
            connection = mock(Connection.class);
            when(connection.id()).thenReturn(id() + "/" + System.identityHashCode(connection));
            when(connection.isOpen()).thenReturn(true);
            doAnswer(invocation -> {
                frames.add(json.valueToTree(invocation.getArgument(1)));
                return null;
            }).when(router).send(eq(connection), any(WsEnvelope.class));
            lifecycle.connect(principal, connection);
        }

        void drop() {
            lifecycle.closed(principal, connection);
        }

        void mute(boolean enabled) {
            ActorPrincipal updated = new ActorPrincipal(
                    principal.actorId(),
                    principal.userId(),
                    principal.role(),
                    principal.tokenId(),
                    principal.expiresAt(),
                    principal.nickname(),
                    principal.avatarCode(),
                    enabled ? ClockUtil.toBusinessTime(clock.instant()).plusHours(1) : null
            );
            sessions.withActive(principal, entry -> {
                rooms.profileUpdated(entry, updated);
                return null;
            });
        }

        void send(String type, ObjectNode data) {
            lifecycle.onMessage(
                    principal,
                    connection,
                    entry -> rooms.command(entry, new Inbound(
                            type,
                            "req-" + frames.size(),
                            data
                    ))
            );
        }

        void command(String command, ObjectNode data) {
            send("GAME_CMD", data.put("cmd", command));
        }

        void chat(String content) {
            send("CHAT_SEND", json.createObjectNode().put("content", content));
        }

        JsonNode sync(String roomCode) {
            send("ROOM_SYNC", json.createObjectNode().put("roomCode", roomCode));
            return snapshot();
        }

        JsonNode snapshot() {
            return latest("GAME_SNAPSHOT");
        }

        JsonNode latest(String type) {
            return frames.reversed().stream().filter(frame -> type.equals(frame.path("type").asText()))
                    .map(frame -> frame.path("data")).findFirst().orElseThrow();
        }

        JsonNode event(String eventType) {
            return frames.reversed().stream()
                    .map(frame -> frame.path("data"))
                    .filter(data -> eventType.equals(data.path("eventType").asText()))
                    .findFirst().orElseThrow();
        }

        long count(String type) {
            return frames.stream().filter(frame -> type.equals(frame.path("type").asText())).count();
        }

        long countEvent(String eventType) {
            return frames.stream().filter(frame -> eventType.equals(frame.at("/data/eventType").asText())).count();
        }
    }
}

package com.juwan.platform.game.gomoku;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.foundation.room.EngineDispatchResult;
import com.juwan.platform.foundation.room.EngineDispatchResult.OutboundPacket;
import com.juwan.platform.foundation.room.EngineDispatchResult.ScheduledTask;
import com.juwan.platform.foundation.room.ForfeitReason;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.GameEngine;
import com.juwan.platform.foundation.room.GameInitResult;
import com.juwan.platform.foundation.room.MatchSettledEvent.EndType;
import com.juwan.platform.foundation.room.MatchSettledEvent.Outcome;
import com.juwan.platform.foundation.room.MatchSettledEvent.PlayerResult;
import com.juwan.platform.foundation.room.MatchSettledEvent.Settlement;
import com.juwan.platform.foundation.room.MatchStartContext;
import com.juwan.platform.foundation.room.RoomContext;
import com.juwan.platform.foundation.room.ViewerIdentity;
import com.juwan.platform.game.gomoku.GomokuSnapshot.Color;
import com.juwan.platform.game.gomoku.GomokuSnapshot.Kind;
import com.juwan.platform.game.gomoku.GomokuSnapshot.Move;
import com.juwan.platform.game.gomoku.GomokuSnapshot.Negotiation;
import com.juwan.platform.game.gomoku.GomokuState.Assignment;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** 在房间锁内裁定落子、协商和首个有效超时，并生成不可回写的对局结果。 */
@Component
public final class GomokuEngine implements GameEngine {

    private static final String STEP_TIMEOUT = "STEP_TIMEOUT";
    private static final String NEGOTIATION_TIMEOUT = "NEGOTIATION_TIMEOUT";
    private static final long NEGOTIATION_MS = 10_000;

    private final ObjectMapper json;

    public GomokuEngine(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public GameCode gameCode() {
        return GameCode.GOMOKU;
    }

    @Override
    public GameInitResult initMatch(RoomContext room, MatchStartContext start) {
        var players = start.participants();
        if (players.size() != 2 || players.getFirst().seatNo() != 0 || players.getLast().seatNo() != 1) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID, "五子棋需要两位玩家");
        }

        String seat0 = players.getFirst().actorId();
        String seat1 = players.getLast().actorId();
        boolean seat0Black;
        if (room.rematchToken() instanceof Assignment previous
                && previous.seat0ActorId().equals(seat0) && previous.seat1ActorId().equals(seat1)) {
            seat0Black = previous.whiteActorId().equals(seat0);
        } else {
            seat0Black = ThreadLocalRandom.current().nextBoolean();
        }
        Assignment assignment = new Assignment(
                seat0,
                seat1,
                seat0Black ? seat0 : seat1,
                seat0Black ? seat1 : seat0
        );
        GomokuState state = new GomokuState(
                assignment,
                (int) room.ruleConfig().getOrDefault("stepLimitSec", 45),
                start.startedAtTs()
        );
        return new GameInitResult(
                state,
                new EngineDispatchResult(
                        List.of(),
                        List.of(stepTimer(state)),
                        Set.of(),
                        null
                ),
                assignment
        );
    }

    @Override
    public EngineDispatchResult handleCommand(
            RoomContext room,
            String actorId,
            String cmdType,
            JsonNode payload,
            long now
    ) {
        GomokuState state = state(room);
        if (state.finished || !state.undoRemain.containsKey(actorId)
                || now >= state.turnDeadlineTs || earlierGraceLoser(room, state, now) != null) {
            throw denied("当前步时已结束或玩家不可操作");
        }

        return switch (cmdType) {
            case "PLACE_STONE" -> place(
                    room,
                    state,
                    actorId,
                    payload,
                    now
            );
            case "REQUEST_UNDO" -> ask(
                    state,
                    actorId,
                    Kind.UNDO,
                    now
            );
            case "REQUEST_DRAW" -> ask(
                    state,
                    actorId,
                    Kind.DRAW,
                    now
            );
            case "RESPOND_NEGOTIATE" -> respond(
                    room,
                    state,
                    actorId,
                    payload,
                    now
            );
            case "SURRENDER" -> {
                if (state.history.size() < 6) {
                    throw denied("第 6 手后方可认输");
                }
                yield finish(
                        room,
                        state,
                        EndType.EARLY_END,
                        state.opponentOf(actorId),
                        "SURRENDER",
                        null,
                        List.of()
                );
            }
            default -> throw denied("不支持的五子棋指令");
        };
    }

    private EngineDispatchResult place(
            RoomContext room,
            GomokuState state,
            String actorId,
            JsonNode payload,
            long now
    ) {
        if (!state.actorFor(state.turn).equals(actorId)) {
            throw denied("还未轮到你落子");
        }
        int x = coordinate(payload.path("x"));
        int y = coordinate(payload.path("y"));
        if (!GomokuState.onBoard(x, y) || state.board[x][y] != 0) {
            throw denied("请选择空白的棋盘交叉点");
        }

        Move move = new Move(
                state.history.size() + 1,
                state.turn,
                x,
                y
        );
        state.board[x][y] = state.turn.cell;
        state.history.add(move);
        state.winningLine = state.lineThrough(move);
        if (!state.winningLine.isEmpty() || state.history.size() == GomokuState.BOARD_SIZE * GomokuState.BOARD_SIZE) {
            boolean won = !state.winningLine.isEmpty();
            return finish(
                    room,
                    state,
                    EndType.NORMAL,
                    won ? actorId : null,
                    won ? "FIVE_IN_A_ROW" : "BOARD_FULL",
                    null,
                    List.of(stonePlaced(move, null, null))
            );
        }

        state.turn = state.turn.opposite();
        state.resetTurnDeadline(now);
        return advanceTurn(
                room,
                state,
                stonePlaced(move, state.turn, state.turnDeadlineTs),
                Set.of()
        );
    }

    private EngineDispatchResult ask(
            GomokuState state,
            String actorId,
            Kind kind,
            long now
    ) {
        if (state.negotiation != null) {
            throw denied("已有协商正在进行");
        }
        boolean undo = kind == Kind.UNDO;
        Move last = state.lastMove();
        if (undo && (last == null || !state.actorFor(last.color()).equals(actorId))) {
            throw denied("仅刚落子的一方可以请求悔棋");
        }
        if (!undo && state.history.size() < 10) {
            throw denied("第 10 手后方可求和");
        }

        Map<String, Integer> quota = undo ? state.undoRemain : state.drawRemain;
        int remaining = quota.get(actorId);
        if (remaining == 0) {
            throw denied("本局协商次数已用完");
        }

        quota.put(actorId, remaining - 1);
        state.negotiationStepCount = state.history.size();
        state.negotiation = new Negotiation(
                UUID.randomUUID().toString(),
                kind,
                actorId,
                now + NEGOTIATION_MS
        );
        ObjectNode event = json.valueToTree(state.negotiation);
        event.put("eventType", "NEGOTIATE_ASK");
        event.put("remaining", remaining - 1);
        return new EngineDispatchResult(
                List.of(OutboundPacket.gameEvent(event)),
                List.of(negotiationTimer(state)),
                Set.of(),
                null
        );
    }

    private EngineDispatchResult respond(
            RoomContext room,
            GomokuState state,
            String actorId,
            JsonNode payload,
            long now
    ) {
        Negotiation pending = state.negotiation;
        JsonNode accept = payload.path("accept");
        if (pending == null || pending.fromActorId().equals(actorId) || !accept.isBoolean()
                || !pending.requestId().equals(payload.path("requestId").textValue()) || now >= pending.expireTs()) {
            throw denied("该协商无法响应");
        }

        boolean unchanged = state.history.size() == state.negotiationStepCount;
        boolean accepted = accept.booleanValue() && (pending.kind() == Kind.DRAW || unchanged);
        if (accepted && pending.kind() == Kind.DRAW) {
            OutboundPacket agreement = negotiationResult(
                    state,
                    true,
                    null
            );
            return finish(
                    room,
                    state,
                    EndType.NORMAL,
                    null,
                    "AGREED_DRAW",
                    null,
                    List.of(agreement)
            );
        }
        if (!accepted) {
            return rejectNegotiation(state);
        }

        Move undone = state.history.removeLast();
        state.board[undone.x()][undone.y()] = 0;
        state.turn = undone.color();
        state.resetTurnDeadline(now);
        OutboundPacket rollback = negotiationResult(
                state,
                true,
                undone
        );
        state.negotiation = null;
        return advanceTurn(
                room,
                state,
                rollback,
                Set.of(NEGOTIATION_TIMEOUT)
        );
    }

    @Override
    public EngineDispatchResult handleScheduledCommand(
            RoomContext room,
            String cmdType,
            JsonNode payload,
            long now
    ) {
        GomokuState state = state(room);
        EngineDispatchResult elapsed = settleElapsed(room, state, now);
        if (elapsed != null) {
            return elapsed;
        }
        if (NEGOTIATION_TIMEOUT.equals(cmdType) && state.negotiation != null
                && now >= state.negotiation.expireTs()) {
            return rejectNegotiation(state);
        }
        return EngineDispatchResult.empty();
    }

    @Override
    public EngineDispatchResult onPlayerPresenceChanged(
            RoomContext room,
            String actorId,
            boolean online,
            long now
    ) {
        GomokuState state = state(room);
        // 判定刚到期的步时仍使用变化前的在线记录，避免晚到重连改写已经触发的结果。
        EngineDispatchResult elapsed = settleElapsed(room, state, now);
        if (elapsed != null) {
            return elapsed;
        }
        if (online) {
            state.offlineActors.remove(actorId);
        } else {
            state.offlineActors.add(actorId);
        }
        return EngineDispatchResult.empty();
    }

    @Override
    public EngineDispatchResult onPlayerForfeit(
            RoomContext room,
            String actorId,
            ForfeitReason reason,
            long now
    ) {
        GomokuState state = state(room);
        EngineDispatchResult elapsed = settleElapsed(room, state, now);
        if (elapsed != null) {
            return elapsed;
        }
        return finish(
                room,
                state,
                EndType.EARLY_END,
                state.opponentOf(actorId),
                reason.name(),
                actorId,
                List.of()
        );
    }

    private EngineDispatchResult settleElapsed(
            RoomContext room,
            GomokuState state,
            long now
    ) {
        if (state.finished) {
            return EngineDispatchResult.empty();
        }
        String graceLoser = earlierGraceLoser(room, state, now);
        if (graceLoser == null && now < state.turnDeadlineTs) {
            return null;
        }

        // 首个有效超时若遇到双离线，本局不产生战绩，双方也不计单方判负。
        boolean bothOffline = state.offlineActors.size() == 2;
        String loser = graceLoser == null ? state.actorFor(state.turn) : graceLoser;
        String reason = graceLoser == null ? STEP_TIMEOUT : ForfeitReason.GRACE_TIMEOUT.name();
        return finish(
                room,
                state,
                bothOffline ? EndType.INVALID : EndType.EARLY_END,
                bothOffline ? null : state.opponentOf(loser),
                bothOffline ? "BOTH_OFFLINE" : reason,
                bothOffline ? null : graceLoser,
                List.of()
        );
    }

    private String earlierGraceLoser(
            RoomContext room,
            GomokuState state,
            long now
    ) {
        for (String actorId : state.offlineActors) {
            Long graceDeadline = room.seatGraceDeadline(actorId);
            if (graceDeadline != null && graceDeadline <= now && graceDeadline < state.turnDeadlineTs) {
                return actorId;
            }
        }
        return null;
    }

    @Override
    public GomokuSnapshot buildSnapshotForViewer(
            RoomContext room,
            ViewerIdentity viewer,
            long now
    ) {
        GomokuState state = state(room);
        return new GomokuSnapshot(
                gameCode(),
                room.matchNo(),
                state.copyBoard(),
                state.history.size(),
                state.lastMove(),
                state.assignment.blackActorId(),
                state.assignment.whiteActorId(),
                state.finished ? null : state.turn,
                state.finished ? null : state.turnDeadlineTs,
                state.stepLimitSec,
                Map.copyOf(state.undoRemain),
                Map.copyOf(state.drawRemain),
                state.negotiation,
                state.winningLine.stream().map(int[]::clone).toList()
        );
    }

    private EngineDispatchResult advanceTurn(
            RoomContext room,
            GomokuState state,
            OutboundPacket event,
            Set<String> cancelTasks
    ) {
        // 旧步时随阶段纪元失效，仍待处理的协商沿用原来的截止时间。
        room.advancePhase();
        var tasks = state.negotiation == null
                ? List.of(stepTimer(state))
                : List.of(stepTimer(state), negotiationTimer(state));
        return new EngineDispatchResult(
                List.of(event),
                tasks,
                cancelTasks,
                null
        );
    }

    private EngineDispatchResult rejectNegotiation(GomokuState state) {
        OutboundPacket event = negotiationResult(
                state,
                false,
                null
        );
        state.negotiation = null;
        return new EngineDispatchResult(
                List.of(event),
                List.of(),
                Set.of(NEGOTIATION_TIMEOUT),
                null
        );
    }

    private EngineDispatchResult finish(
            RoomContext room,
            GomokuState state,
            EndType end,
            String winner,
            String reason,
            String forfeit,
            List<OutboundPacket> events
    ) {
        state.finished = true;
        state.negotiation = null;
        ObjectNode summary = json.createObjectNode()
                .put("reason", reason)
                .put("stepCount", state.history.size());
        summary.set("winningLine", json.valueToTree(state.winningLine));
        List<PlayerResult> results = room.match().participants().stream().map(player -> {
            String id = player.actorId();
            Color color = state.assignment.blackActorId().equals(id) ? Color.BLACK : Color.WHITE;
            Outcome outcome = end == EndType.INVALID ? Outcome.DNF : Outcome.DRAW;
            if (winner != null) {
                outcome = winner.equals(id) ? Outcome.WIN : Outcome.LOSE;
            }
            return new PlayerResult(
                    player.seatNo(),
                    color.name(),
                    outcome == Outcome.LOSE ? 2 : 1,
                    outcome,
                    0,
                    null,
                    null,
                    null,
                    null,
                    id.equals(forfeit)
            );
        }).toList();
        Settlement settlement = new Settlement(
                end,
                summary,
                results
        );
        return new EngineDispatchResult(
                events,
                List.of(),
                Set.of(),
                settlement
        );
    }

    private OutboundPacket stonePlaced(
            Move move,
            Color next,
            Long deadline
    ) {
        ObjectNode event = json.valueToTree(move);
        event.put("eventType", "STONE_PLACED");
        event.put("nextTurnColor", next == null ? null : next.name());
        event.put("turnDeadlineTs", deadline);
        return OutboundPacket.gameEvent(event);
    }

    private OutboundPacket negotiationResult(
            GomokuState state,
            boolean accepted,
            Move undone
    ) {
        ObjectNode event = json.createObjectNode()
                .put("eventType", "NEGOTIATE_RESULT")
                .put("requestId", state.negotiation.requestId())
                .put("kind", state.negotiation.kind().name())
                .put("accepted", accepted);
        if (undone != null) {
            event.set("rolledBackMove", json.valueToTree(undone));
            event.set("lastMove", json.valueToTree(state.lastMove()));
            event.put("nextTurnColor", state.turn.name());
            event.put("turnDeadlineTs", state.turnDeadlineTs);
        }
        return OutboundPacket.gameEvent(event);
    }

    private ScheduledTask stepTimer(GomokuState state) {
        return new ScheduledTask(
                STEP_TIMEOUT,
                state.turnDeadlineTs,
                STEP_TIMEOUT,
                null
        );
    }

    private ScheduledTask negotiationTimer(GomokuState state) {
        return new ScheduledTask(
                NEGOTIATION_TIMEOUT,
                state.negotiation.expireTs(),
                NEGOTIATION_TIMEOUT,
                null
        );
    }

    private int coordinate(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw denied("落子坐标必须为整数");
        }
        return value.intValue();
    }

    private GomokuState state(RoomContext room) {
        return (GomokuState) room.gameState();
    }

    private BizException denied(String message) {
        return new BizException(ErrorCode.GAME_ACTION_DENIED, message);
    }
}

package com.juwan.platform.game.minesweeper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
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
import com.juwan.platform.game.minesweeper.BoardGenerator.Board;
import com.juwan.platform.game.minesweeper.BoardGenerator.Difficulty;
import com.juwan.platform.game.minesweeper.BoardGenerator.Options;
import com.juwan.platform.game.minesweeper.MinesweeperSnapshot.Cell;
import com.juwan.platform.game.minesweeper.MinesweeperSnapshot.CellChange;
import com.juwan.platform.game.minesweeper.MinesweeperSnapshot.PersonalBoard;
import com.juwan.platform.game.minesweeper.MinesweeperState.CellState;
import com.juwan.platform.game.minesweeper.MinesweeperState.Racer;
import com.juwan.platform.game.minesweeper.MinesweeperState.Status;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.juwan.platform.foundation.room.EngineDispatchResult.OutboundPacket.gameEvent;
import static com.juwan.platform.foundation.room.EngineDispatchResult.OutboundPacket.privateGameEvent;
import static com.juwan.platform.game.minesweeper.MinesweeperState.HIT_PENALTY_MS;
import static com.juwan.platform.game.minesweeper.MinesweeperState.PROGRESS_INTERVAL_MS;

/** 在同一只读雷图上裁定各自盘面、竞速时限和成绩，所有回调均持有房间锁。 */
@Component
public final class MinesweeperEngine implements GameEngine {

    private static final String END = "MINESWEEPER_RACE_TIMEOUT";
    private static final String SAMPLE = "MINESWEEPER_PACE_SAMPLE";
    private static final String FLUSH = "MINESWEEPER_PROGRESS_FLUSH";
    private static final String THAW = "MINESWEEPER_THAW";
    private static final int FREEZE_MS = 3_000;
    private static final int MAX_HITS = 5;
    private static final int SPRINT_MS = 60_000;

    private static final Comparator<Racer> RESULT_ORDER = Comparator
            .comparing((Racer racer) -> racer.status != Status.FINISHED)
            .thenComparingInt(racer -> racer.status == Status.FINISHED
                    ? racer.durationScoreMs() : -racer.revealedSafeCount)
            .thenComparingInt(racer -> racer.mineHits);

    private final ObjectMapper json;
    private final boolean fixtureEnabled;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public MinesweeperEngine(
            ObjectMapper json,
            @Value("${app.testing.fixture-enabled:false}") boolean fixtureEnabled
    ) {
        this.json = json;
        this.fixtureEnabled = fixtureEnabled;
    }

    @Override
    public GameCode gameCode() {
        return GameCode.MINESWEEPER;
    }

    @Override
    public void verifyStart(RoomContext room) {
        options(room, difficulty(room));
    }

    @Override
    public GameInitResult initMatch(RoomContext room, MatchStartContext startCtx) {
        Difficulty difficulty = difficulty(room);
        Options options = options(room, difficulty);
        Board board = BoardGenerator.generate(
                difficulty,
                options,
                options.seed() == null ? random.nextLong() : options.seed()
        );
        MinesweeperState state = new MinesweeperState(board, startCtx);
        return new GameInitResult(
                state,
                new EngineDispatchResult(
                        List.of(),
                        List.of(task(END, state.deadlineTs), task(SAMPLE, state.nextSampleTs)),
                        Set.of(),
                        null
                )
        );
    }

    @Override
    public EngineDispatchResult handleCommand(
            RoomContext room,
            String actorId,
            String cmdType,
            JsonNode payload,
            long nowMs
    ) {
        MinesweeperState state = state(room);
        Racer racer = state.racers.get(actorId);
        if (state.ended || nowMs >= state.deadlineTs || racer == null || racer.status != Status.RACING) {
            throw denied("当前棋盘已锁定或对局已结束");
        }
        if (racer.activeFreeze(nowMs) != null) {
            throw denied("踩雷冷却中");
        }

        Board board = state.board;
        int index = board.index(coordinate(payload.path("x")), coordinate(payload.path("y")));
        int elapsed = state.elapsed(nowMs);
        int previousHits = racer.mineHits;
        List<Integer> changed = new ArrayList<>();
        recordDueSamples(state, nowMs);
        boolean protectedReveal = switch (cmdType) {
            case "REVEAL" -> reveal(
                    board,
                    racer,
                    index,
                    elapsed,
                    changed
            );
            case "TOGGLE_FLAG" -> {
                toggleFlag(racer, index);
                changed.add(index);
                yield false;
            }
            case "CHORD" -> {
                chord(
                        board,
                        racer,
                        index,
                        elapsed,
                        changed
                );
                yield false;
            }
            default -> throw denied("未知的扫雷指令");
        };

        List<ScheduledTask> tasks = new ArrayList<>();
        List<OutboundPacket> packets = new ArrayList<>();
        racer.pace.progress(racer.revealedSafeCount, elapsed);
        if (racer.mineHits > previousHits) {
            racer.pace.sample(racer.revealedSafeCount, elapsed);
            if (racer.mineHits >= MAX_HITS) {
                racer.end(Status.DNF, elapsed);
            } else {
                racer.freezeUntilTs = nowMs + FREEZE_MS;
                tasks.add(new ScheduledTask(
                        THAW + ":" + actorId,
                        racer.freezeUntilTs,
                        THAW,
                        TextNode.valueOf(actorId)
                ));
            }
        }
        if (racer.status == Status.RACING && racer.revealedSafeCount == board.difficulty.safeCount()) {
            racer.end(Status.FINISHED, elapsed);
            startSprint(
                    state,
                    nowMs,
                    packets,
                    tasks
            );
        }

        // changedCells 和个人保护标记只发送给本盘拥有者，其他成员只收到聚合进度。
        packets.addFirst(privateGameEvent(
                actorId,
                Map.of(
                        "eventType", "MINESWEEPER_CELLS_CHANGED",
                        "changedCells", cellChanges(
                                board,
                                racer,
                                changed
                        ),
                        "firstRevealProtectionAvailable", racer.protectionAvailable,
                        "protectionTriggered", protectedReveal,
                        "progress", state.progress(racer, nowMs)
                )
        ));
        racer.progressDirty = true;
        return finishOrDispatch(
                state,
                nowMs,
                packets,
                tasks,
                EndType.NORMAL
        );
    }

    @Override
    public EngineDispatchResult handleScheduledCommand(
            RoomContext room,
            String cmdType,
            JsonNode payload,
            long nowMs
    ) {
        MinesweeperState state = state(room);
        if (state.ended) {
            return EngineDispatchResult.empty();
        }

        if (nowMs >= state.deadlineTs) {
            return timeout(state);
        }

        List<OutboundPacket> packets = new ArrayList<>();
        List<ScheduledTask> tasks = new ArrayList<>();
        switch (cmdType) {
            case SAMPLE -> {
                recordDueSamples(state, nowMs);
                if (state.nextSampleTs < state.deadlineTs) {
                    tasks.add(task(SAMPLE, state.nextSampleTs));
                }
            }
            case FLUSH -> {
                state.progressFlushTs = null;
                collectProgress(
                        state,
                        nowMs,
                        packets,
                        tasks
                );
            }
            case THAW -> {
                Racer racer = state.racers.get(payload.textValue());
                if (racer != null && racer.freezeUntilTs != null && nowMs >= racer.freezeUntilTs) {
                    racer.freezeUntilTs = null;
                    racer.progressDirty = true;
                    collectProgress(
                            state,
                            nowMs,
                            packets,
                            tasks
                    );
                }
            }
            default -> {
                // 冲刺会替换局时任务，同一阶段的旧回调无权提前结算。
                return EngineDispatchResult.empty();
            }
        }
        return new EngineDispatchResult(
                packets,
                tasks,
                Set.of(),
                null
        );
    }

    @Override
    public Object buildSnapshotForViewer(
            RoomContext room,
            ViewerIdentity viewer,
            long nowMs
    ) {
        MinesweeperState state = state(room);
        Board board = state.board;
        Racer racer = state.racers.get(viewer.viewerActorId());
        PersonalBoard myBoard = viewer.viewerRole() == ViewerIdentity.Role.SEATED_PLAYER && racer != null
                ? personalBoard(board, racer) : null;
        return new MinesweeperSnapshot(
                gameCode(),
                room.matchNo(),
                board.difficulty,
                board.difficulty.size,
                board.difficulty.size,
                state.ended ? null : state.deadlineTs,
                state.sprint && !state.ended,
                state.racers.values().stream().collect(Collectors.toUnmodifiableMap(
                        player -> player.participant.actorId(),
                        player -> player.participant.nickname()
                )),
                state.racers.values().stream().map(player -> state.progress(player, nowMs)).toList(),
                myBoard
        );
    }

    @Override
    public EngineDispatchResult onPlayerForfeit(
            RoomContext room,
            String actorId,
            ForfeitReason reason,
            long nowMs
    ) {
        MinesweeperState state = state(room);
        if (nowMs >= state.deadlineTs && !state.ended) {
            return timeout(state);
        }

        Racer racer = state.racers.get(actorId);
        // 已完赛成绩在宽限期到期后保留，只有仍在竞速的席位按判离未完赛。
        if (state.ended || racer == null || racer.status != Status.RACING) {
            return EngineDispatchResult.empty();
        }

        recordDueSamples(state, nowMs);
        racer.forfeit = true;
        racer.end(Status.DNF, state.elapsed(nowMs));
        return finishOrDispatch(
                state,
                nowMs,
                new ArrayList<>(),
                new ArrayList<>(),
                EndType.EARLY_END
        );
    }

    private boolean reveal(
            Board board,
            Racer racer,
            int index,
            int elapsed,
            List<Integer> changed
    ) {
        if (racer.cells[index] != CellState.HIDDEN) {
            throw denied("仅可直接翻开未知格");
        }

        boolean protectedReveal = racer.protectionAvailable && board.value(index) < 0;
        racer.protectionAvailable = false;
        if (protectedReveal) {
            // 首击保护仅修改本人盘面。拔旗后再次翻开同一格仍会踩雷。
            toggleFlag(racer, index);
            changed.add(index);
        } else {
            openCell(
                    board,
                    racer,
                    index,
                    elapsed,
                    changed
            );
        }
        return protectedReveal;
    }

    private void toggleFlag(Racer racer, int index) {
        switch (racer.cells[index]) {
            case HIDDEN -> {
                racer.cells[index] = CellState.FLAGGED;
                racer.flagCount++;
            }
            case FLAGGED -> {
                racer.cells[index] = CellState.HIDDEN;
                racer.flagCount--;
            }
            default -> throw denied("只能给未知格插旗或拔旗");
        }
    }

    private void chord(
            Board board,
            Racer racer,
            int index,
            int elapsed,
            List<Integer> changed
    ) {
        int number = board.value(index);
        if (racer.cells[index] != CellState.REVEALED_SAFE || number <= 0) {
            throw denied("仅可快捷翻开已揭示的数字格");
        }

        List<Integer> neighbors = board.neighbors(index);
        long knownMines = neighbors.stream()
                .filter(cell -> isMarked(racer.cells[cell]))
                .count();
        if (knownMines != number || neighbors.stream().noneMatch(cell -> racer.cells[cell] == CellState.HIDDEN)) {
            throw denied("相邻标记数不符或没有待翻开的格子");
        }

        for (int adjacent : neighbors) {
            if (racer.mineHits >= MAX_HITS) {
                break;
            }
            if (racer.cells[adjacent] == CellState.HIDDEN) {
                openCell(
                        board,
                        racer,
                        adjacent,
                        elapsed,
                        changed
                );
            }
        }
    }

    private boolean isMarked(CellState cell) {
        return cell == CellState.FLAGGED || cell == CellState.EXPLODED_LOCKED;
    }

    private void openCell(
            Board board,
            Racer racer,
            int index,
            int elapsed,
            List<Integer> changed
    ) {
        if (board.value(index) < 0) {
            racer.cells[index] = CellState.EXPLODED_LOCKED;
            racer.mineHits++;
            racer.pace.hit(elapsed);
            changed.add(index);
            return;
        }

        // 入队时翻开以去重，零格只展开未知的安全邻格，保留该玩家先前的旗。
        revealSafe(
                racer,
                index,
                changed
        );
        var queue = new ArrayDeque<Integer>();
        if (board.value(index) == 0) {
            queue.add(index);
        }
        while (!queue.isEmpty()) {
            for (int adjacent : board.neighbors(queue.removeFirst())) {
                if (racer.cells[adjacent] == CellState.HIDDEN && board.value(adjacent) >= 0) {
                    revealSafe(
                            racer,
                            adjacent,
                            changed
                    );
                    if (board.value(adjacent) == 0) {
                        queue.add(adjacent);
                    }
                }
            }
        }
    }

    private void revealSafe(
            Racer racer,
            int index,
            List<Integer> changed
    ) {
        racer.cells[index] = CellState.REVEALED_SAFE;
        racer.revealedSafeCount++;
        changed.add(index);
    }

    private void startSprint(
            MinesweeperState state,
            long nowMs,
            List<OutboundPacket> packets,
            List<ScheduledTask> tasks
    ) {
        if (state.sprint) {
            return;
        }

        state.sprint = true;
        long newDeadline = nowMs + SPRINT_MS;
        if (newDeadline < state.deadlineTs) {
            // 同一竞速阶段只替换局时任务，宽限、冻结及采样沿用原截止时间。
            state.deadlineTs = newDeadline;
            tasks.add(task(END, newDeadline));
        }
        packets.add(gameEvent(Map.of(
                "eventType", "MINESWEEPER_FINAL_COUNTDOWN",
                "deadlineTs", state.deadlineTs
        )));
    }

    private void recordDueSamples(MinesweeperState state, long nowMs) {
        long through = Math.min(state.deadlineTs, nowMs);
        while (state.nextSampleTs <= through) {
            int elapsed = state.elapsed(state.nextSampleTs);
            for (Racer racer : state.racers.values()) {
                if (racer.status == Status.RACING) {
                    racer.pace.sample(racer.revealedSafeCount, elapsed);
                }
            }
            state.nextSampleTs += PaceTracker.SAMPLE_INTERVAL_MS;
        }
    }

    private void collectProgress(
            MinesweeperState state,
            long nowMs,
            List<OutboundPacket> packets,
            List<ScheduledTask> tasks
    ) {
        Long next = null;
        for (Racer racer : state.racers.values()) {
            if (!racer.progressDirty) {
                continue;
            }

            long due = racer.lastProgressTs + PROGRESS_INTERVAL_MS;
            if (nowMs < due) {
                next = next == null ? due : Math.min(next, due);
                continue;
            }

            ObjectNode event = json.valueToTree(state.progress(racer, nowMs));
            event.put("eventType", "MINESWEEPER_PROGRESS");
            packets.add(gameEvent(event));
            racer.progressDirty = false;
            racer.lastProgressTs = nowMs;
        }
        if (next != null && !next.equals(state.progressFlushTs)) {
            state.progressFlushTs = next;
            tasks.add(task(FLUSH, next));
        }
    }

    private EngineDispatchResult finishOrDispatch(
            MinesweeperState state,
            long nowMs,
            List<OutboundPacket> packets,
            List<ScheduledTask> tasks,
            EndType endType
    ) {
        if (state.racers.values().stream().noneMatch(racer -> racer.status == Status.RACING)) {
            return settled(
                    state,
                    packets,
                    endType,
                    "RACE_COMPLETED"
            );
        }
        collectProgress(
                state,
                nowMs,
                packets,
                tasks
        );
        return new EngineDispatchResult(
                packets,
                tasks,
                Set.of(),
                null
        );
    }

    private EngineDispatchResult timeout(MinesweeperState state) {
        recordDueSamples(state, state.deadlineTs);
        for (Racer racer : state.racers.values()) {
            if (racer.status == Status.RACING) {
                racer.end(Status.DNF, state.elapsed(state.deadlineTs));
            }
        }
        return settled(
                state,
                List.of(),
                EndType.NORMAL,
                "RACE_TIMEOUT"
        );
    }

    private EngineDispatchResult settled(
            MinesweeperState state,
            List<OutboundPacket> packets,
            EndType endType,
            String reason
    ) {
        state.ended = true;
        List<Racer> ranked = state.racers.values().stream()
                .sorted(RESULT_ORDER.thenComparingInt(racer -> racer.participant.seatNo()))
                .toList();

        var summary = json.createObjectNode();
        summary.put("reason", reason);
        summary.put("difficulty", state.board.difficulty.name());
        var comparison = summary.putArray("paceComparison");
        List<PlayerResult> results = new ArrayList<>();
        int rank = 0;
        for (int index = 0; index < ranked.size(); index++) {
            Racer racer = ranked.get(index);
            if (index == 0 || RESULT_ORDER.compare(racer, ranked.get(index - 1)) != 0) {
                rank = index + 1;
            }

            boolean finished = racer.status == Status.FINISHED;
            Integer duration = racer.durationScoreMs();
            Integer actual = finished ? racer.endedAtMs : null;
            ObjectNode stats = json.valueToTree(racer.pace.snapshot());
            var line = stats.deepCopy();
            line.put("actorId", racer.participant.actorId());
            line.put("status", racer.status.name());
            line.put("elapsedMs", racer.endedAtMs);
            line.put("actualFinishMs", actual);
            line.put("durationScoreMs", duration);
            line.put("penaltyMs", racer.mineHits * HIT_PENALTY_MS);
            line.put("mineHits", racer.mineHits);
            line.put("revealedSafeCount", racer.revealedSafeCount);
            line.put("totalSafeCount", state.board.difficulty.safeCount());
            line.put("remainingMines", state.progress(racer, state.deadlineTs).remainingMines());
            comparison.add(line);
            results.add(new PlayerResult(
                    racer.participant.seatNo(),
                    null,
                    rank,
                    finished ? rank == 1 ? Outcome.WIN : Outcome.LOSE : Outcome.DNF,
                    0,
                    duration,
                    racer.mineHits,
                    actual,
                    stats,
                    racer.forfeit
            ));
        }
        return new EngineDispatchResult(
                packets,
                List.of(),
                Set.of(),
                new Settlement(
                        endType,
                        summary,
                        results
                )
        );
    }

    private PersonalBoard personalBoard(Board board, Racer racer) {
        List<List<Cell>> rows = new ArrayList<>();
        for (int y = 0; y < board.difficulty.size; y++) {
            List<Cell> row = new ArrayList<>();
            for (int x = 0; x < board.difficulty.size; x++) {
                int index = board.index(x, y);
                Integer number = visibleNumber(
                        board,
                        racer,
                        index
                );
                row.add(new Cell(racer.cells[index], number));
            }
            rows.add(List.copyOf(row));
        }
        return new PersonalBoard(
                board.start.x(),
                board.start.y(),
                racer.protectionAvailable,
                List.copyOf(rows)
        );
    }

    private List<CellChange> cellChanges(
            Board board,
            Racer racer,
            List<Integer> indexes
    ) {
        int size = board.difficulty.size;
        return indexes.stream().map(index -> new CellChange(
                index % size,
                index / size,
                racer.cells[index],
                visibleNumber(
                        board,
                        racer,
                        index
                )
        )).toList();
    }

    private Integer visibleNumber(
            Board board,
            Racer racer,
            int index
    ) {
        return racer.cells[index] == CellState.REVEALED_SAFE ? board.value(index) : null;
    }

    private int coordinate(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "坐标必须为整数");
        }
        return value.intValue();
    }

    private ScheduledTask task(String type, long time) {
        return new ScheduledTask(
                type,
                time,
                type,
                NullNode.getInstance()
        );
    }

    private Options options(RoomContext room, Difficulty difficulty) {
        // 即使房间已有夹具，部署开关关闭时也只能使用服务端随机生成的雷图。
        JsonNode fixture = fixtureEnabled ? room.testFixture() : MissingNode.getInstance();
        return Options.read(fixture, difficulty);
    }

    private Difficulty difficulty(RoomContext room) {
        return Difficulty.valueOf((String) room.ruleConfig().getOrDefault("difficulty", "BEGINNER"));
    }

    private MinesweeperState state(RoomContext room) {
        return (MinesweeperState) room.gameState();
    }

    private BizException denied(String detail) {
        return new BizException(ErrorCode.GAME_ACTION_DENIED, detail);
    }
}

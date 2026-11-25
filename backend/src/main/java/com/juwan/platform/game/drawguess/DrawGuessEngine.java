package com.juwan.platform.game.drawguess;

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
import com.juwan.platform.foundation.room.MatchStartContext.Participant;
import com.juwan.platform.foundation.room.RoomContext;
import com.juwan.platform.foundation.room.ViewerIdentity;
import com.juwan.platform.game.drawguess.DrawGuessState.Phase;
import com.juwan.platform.game.drawguess.WordSnapshotProvider.Word;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 在房间锁内完成画猜轮转、猜词计分和分视角消息生成。 */
@Component
public final class DrawGuessEngine implements GameEngine {

    private static final long PICK_MS = 10_000;
    private static final long DRAW_MS = 60_000;
    private static final long HINT_REMAIN_MS = 30_000;
    private static final long REVEAL_MS = 5_000;
    private static final long DRAWER_OFFLINE_MS = 10_000;
    private static final String PHASE_NEXT = "PHASE_NEXT";
    private static final String HINT = "DRAW_HINT";
    private static final String DRAW_OFFLINE_CUT = "DRAW_OFFLINE_CUT";
    private static final Set<String> ROUND_TIMERS = Set.of(
            PHASE_NEXT,
            HINT,
            DRAW_OFFLINE_CUT
    );
    private static final Pattern GUESS_EDGES = Pattern.compile("^[\\s\\p{Z}\\p{P}]+|[\\s\\p{Z}\\p{P}]+$");

    private final WordSnapshotProvider words;
    private final ObjectMapper json;

    public DrawGuessEngine(WordSnapshotProvider words, ObjectMapper json) {
        this.words = words;
        this.json = json;
    }

    @Override
    public GameCode gameCode() {
        return GameCode.DRAW_GUESS;
    }

    @Override
    public void verifyStart(RoomContext room) {
        int players = room.seatedCount();
        requireWordStock(
                words.drawGuessEnabled(),
                players,
                maxRounds(room, players)
        );
    }

    @Override
    public GameInitResult initMatch(RoomContext room, MatchStartContext start) {
        int players = start.participants().size();
        int maxRounds = maxRounds(room, players);
        // 再次读取并校验同一份快照，避免择词途中读到切换后的词表。
        List<Word> stock = words.drawGuessEnabled();
        requireWordStock(
                stock,
                players,
                maxRounds
        );
        var shuffled = new ArrayList<>(stock);
        Collections.shuffle(shuffled, ThreadLocalRandom.current());
        DrawGuessState state = new DrawGuessState(
                start.participants(),
                maxRounds,
                shuffled
        );
        EngineDispatchResult first = beginPicking(
                state,
                0,
                start.startedAtTs()
        );
        return new GameInitResult(state, first);
    }

    @Override
    public EngineDispatchResult handleCommand(
            RoomContext room,
            String actorId,
            String cmdType,
            JsonNode payload,
            long now
    ) {
        DrawGuessState state = state(room);
        if (!Objects.equals(actorId, state.drawerActorId) || !state.inActiveRound()
                || now >= state.deadlineTs || cutDue(state, now)) {
            throw denied("当前不可执行画手操作");
        }
        if (!sameRound(payload, "roundNo", state.roundNo) || !sameRound(payload, "subRoundNo", state.subRoundNo)) {
            throw denied("作画回合已切换");
        }

        if (state.phase == Phase.PICKING_WORD) {
            JsonNode index = payload.path("index");
            if (!"DRAW_PICK_WORD".equals(cmdType) || !index.isIntegralNumber() || !index.canConvertToInt()
                    || index.intValue() < 0 || index.intValue() >= state.candidates.size()) {
                throw denied("请选择有效候选词");
            }
            return startDrawing(
                    room,
                    state,
                    index.intValue(),
                    now
            );
        }

        return switch (cmdType) {
            case "DRAW_STROKE_APPEND" -> events(OutboundPacket.gameEvent(state.canvas.append(payload)));
            case "UNDO_STROKE" -> events(OutboundPacket.gameEvent(event("DRAW_STROKE_UNDONE")
                    .put("strokeId", state.canvas.undo())));
            case "CLEAR_CANVAS" -> {
                state.canvas.clear();
                yield events(OutboundPacket.gameEvent(event("DRAW_CANVAS_CLEARED")));
            }
            default -> throw denied("不支持的画猜指令");
        };
    }

    @Override
    public Optional<EngineDispatchResult> handleChat(
            RoomContext room,
            String actorId,
            String content,
            long now
    ) {
        DrawGuessState state = state(room);
        if (actorId.equals(state.drawerActorId)) {
            throw denied("作画回合不可发言");
        }
        if (state.hitGains.containsKey(actorId)) {
            throw denied("您已猜中，请等待本轮结束");
        }
        if (state.phase != Phase.DRAWING) {
            return Optional.empty();
        }
        if (now >= state.deadlineTs || cutDue(state, now)) {
            throw denied("本轮猜词已截止");
        }
        if (!state.normalizedAnswer.equals(normalizeGuess(content))) {
            return Optional.empty();
        }

        int rank = state.hitGains.size() + 1;
        int gain = Math.max(1, 4 - rank);
        state.hitGains.put(actorId, gain);
        int total = state.scores.merge(
                actorId,
                gain,
                Integer::sum
        );
        // 命中原文始终留在引擎内，公共事件只携带名次与得分。
        var packets = new ArrayList<OutboundPacket>();
        packets.add(OutboundPacket.privateGameEvent(actorId, event("DRAW_GUESS_HIT")
                .put("scoreGain", gain)
                .put("totalScore", total)
                .put("rankOrder", rank)));
        packets.add(OutboundPacket.gameEvent(event("DRAW_PLAYER_GUESSED")
                .put("actorId", actorId)
                .put("nickname", state.playerNames.get(actorId))
                .put("rankOrder", rank)
                .put("scoreGain", gain)));
        return Optional.of(allOnlineGuessersHit(room, state)
                ? reveal(
                        room,
                        state,
                        now,
                        false,
                        packets
                )
                : new EngineDispatchResult(packets, List.of(), Set.of(), null));
    }

    @Override
    public EngineDispatchResult handleScheduledCommand(
            RoomContext room,
            String cmdType,
            JsonNode payload,
            long now
    ) {
        DrawGuessState state = state(room);
        EngineDispatchResult elapsed = advanceIfDue(room, state, now);
        if (elapsed != null) {
            return elapsed;
        }
        if (HINT.equals(cmdType) && state.phase == Phase.DRAWING && state.hintCategory == null
                && now >= state.deadlineTs - HINT_REMAIN_MS) {
            state.hintCategory = state.selectedWord.category();
            return events(OutboundPacket.gameEvent(event("DRAW_HINT_REVEALED")
                    .put("hintCategory", state.hintCategory)));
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
        DrawGuessState state = state(room);
        if (state.phase == Phase.WAITING_FOR_PLAYERS) {
            return startNext(room, state, now);
        }

        boolean drawerChanged = state.inActiveRound() && actorId.equals(state.drawerActorId);
        if (drawerChanged && !online) {
            state.drawerCutTs = now + DRAWER_OFFLINE_MS;
        }
        if (drawerChanged && online && !cutDue(state, now)) {
            state.drawerCutTs = null;
        }
        EngineDispatchResult elapsed = advanceIfDue(room, state, now);
        if (elapsed != null) {
            return elapsed;
        }
        if (drawerChanged) {
            return online
                    ? new EngineDispatchResult(List.of(), List.of(), Set.of(DRAW_OFFLINE_CUT), null)
                    : new EngineDispatchResult(List.of(), List.of(timer(DRAW_OFFLINE_CUT, state.drawerCutTs)),
                            Set.of(), null);
        }
        return finishIfAllHit(room, state, now);
    }

    @Override
    public EngineDispatchResult onPlayerForfeit(
            RoomContext room,
            String actorId,
            ForfeitReason reason,
            long now
    ) {
        DrawGuessState state = state(room);
        state.forfeited.add(actorId);
        if (state.phase == Phase.WAITING_FOR_PLAYERS) {
            return startNext(room, state, now);
        }
        if (state.inActiveRound() && actorId.equals(state.drawerActorId)) {
            boolean naturalEnd = state.phase == Phase.DRAWING && now >= state.deadlineTs && !cutDue(state, now);
            return reveal(
                    room,
                    state,
                    now,
                    !naturalEnd,
                    List.of()
            );
        }
        EngineDispatchResult elapsed = advanceIfDue(room, state, now);
        return elapsed == null ? finishIfAllHit(room, state, now) : elapsed;
    }

    @Override
    public DrawGuessSnapshot buildSnapshotForViewer(
            RoomContext room,
            ViewerIdentity viewer,
            long now
    ) {
        DrawGuessState state = state(room);
        // 在揭晓前即使旁观身份与曾经的画手相同，也不能获得候选词或谜底。
        boolean drawer = viewer.viewerRole() == ViewerIdentity.Role.SEATED_PLAYER
                && viewer.viewerActorId().equals(state.drawerActorId);
        boolean revealed = state.phase == Phase.SUB_SETTLING || state.phase == Phase.FINISHED;
        return new DrawGuessSnapshot(
                gameCode(),
                room.matchNo(),
                state.phase,
                state.roundNo,
                state.subRoundNo,
                state.maxRounds,
                state.players.size(),
                state.drawerActorId,
                state.deadlineTs,
                drawer && state.phase == Phase.PICKING_WORD ? candidates(state) : null,
                (drawer || revealed) && state.selectedWord != null ? state.selectedWord.text() : null,
                state.selectedWord == null ? null : state.selectedWord.length(),
                state.hintCategory,
                Map.copyOf(state.playerNames),
                Map.copyOf(state.scores),
                List.copyOf(state.hitGains.keySet()),
                state.roundScores,
                state.canvas.snapshot(),
                state.canvas.totalReceivedPoints,
                state.canvas.lastStrokeId
        );
    }

    private EngineDispatchResult beginPicking(
            DrawGuessState state,
            int slot,
            long now
    ) {
        state.resetRound();
        state.phase = Phase.PICKING_WORD;
        state.roundNo = slot / state.players.size() + 1;
        state.subRoundNo = slot % state.players.size() + 1;
        state.drawerActorId = state.players.get(slot % state.players.size()).actorId();
        state.nextSlot = slot + 1;
        state.deadlineTs = now + PICK_MS;
        state.candidates = List.of(
                state.unusedWords.removeFirst(),
                state.unusedWords.removeFirst(),
                state.unusedWords.removeFirst()
        );
        ObjectNode choices = event("DRAW_CANDIDATE_WORDS").put("deadlineTs", state.deadlineTs);
        choices.set("words", json.valueToTree(candidates(state)));
        return new EngineDispatchResult(
                List.of(
                        OutboundPacket.gameEvent(roundEvent("DRAW_ROUND_PICKING", state)),
                        OutboundPacket.privateGameEvent(state.drawerActorId, choices)
                ),
                List.of(timer(PHASE_NEXT, state.deadlineTs)),
                ROUND_TIMERS,
                null
        );
    }

    private EngineDispatchResult startDrawing(
            RoomContext room,
            DrawGuessState state,
            int index,
            long now
    ) {
        room.advancePhase();
        state.phase = Phase.DRAWING;
        state.deadlineTs = now + DRAW_MS;
        state.selectedWord = state.candidates.get(index);
        state.normalizedAnswer = normalizeGuess(state.selectedWord.text());
        state.candidates = List.of();
        state.startingGuessers = onlineGuessers(room, state);
        ObjectNode started = roundEvent("DRAW_ROUND_STARTED", state)
                .put("wordLength", state.selectedWord.length());
        started.putNull("hintCategory");
        var tasks = new ArrayList<>(List.of(
                timer(PHASE_NEXT, state.deadlineTs),
                timer(HINT, state.deadlineTs - HINT_REMAIN_MS)
        ));
        // 选词转作画会更换纪元，画手已离线时沿用原来的 10 秒截点。
        if (state.drawerCutTs != null) {
            tasks.add(timer(DRAW_OFFLINE_CUT, state.drawerCutTs));
        }
        return new EngineDispatchResult(
                List.of(
                        OutboundPacket.gameEvent(started),
                        OutboundPacket.privateGameEvent(state.drawerActorId, event("DRAW_WORD_SELECTED")
                                .put("selectedWord", state.selectedWord.text()))
                ),
                tasks,
                ROUND_TIMERS,
                null
        );
    }

    private EngineDispatchResult advanceIfDue(
            RoomContext room,
            DrawGuessState state,
            long now
    ) {
        if (state.inActiveRound() && cutDue(state, now)) {
            return reveal(
                    room,
                    state,
                    now,
                    true,
                    List.of()
            );
        }
        if (state.deadlineTs == null || now < state.deadlineTs) {
            return null;
        }
        return switch (state.phase) {
            case PICKING_WORD -> startDrawing(
                    room,
                    state,
                    0,
                    now
            );
            case DRAWING -> reveal(
                    room,
                    state,
                    now,
                    false,
                    List.of()
            );
            case SUB_SETTLING -> startNext(room, state, now);
            case WAITING_FOR_PLAYERS, FINISHED -> null;
        };
    }

    private boolean cutDue(DrawGuessState state, long now) {
        return state.drawerCutTs != null && state.drawerCutTs <= now && state.drawerCutTs <= state.deadlineTs;
    }

    private EngineDispatchResult finishIfAllHit(
            RoomContext room,
            DrawGuessState state,
            long now
    ) {
        if (state.phase != Phase.DRAWING || !allOnlineGuessersHit(room, state)) {
            return EngineDispatchResult.empty();
        }
        return reveal(
                room,
                state,
                now,
                false,
                List.of()
        );
    }

    private EngineDispatchResult reveal(
            RoomContext room,
            DrawGuessState state,
            long now,
            boolean lostDrawer,
            List<OutboundPacket> previous
    ) {
        room.advancePhase();
        int drawerGain = 0;
        if (state.phase == Phase.DRAWING) {
            state.completedSubRounds++;
            if (!lostDrawer && !state.hitGains.isEmpty()) {
                boolean perfect = state.startingGuessers.size() >= 2
                        && state.hitGains.keySet().containsAll(state.startingGuessers);
                drawerGain = perfect ? 3 : 2;
            }
        }
        var gains = new LinkedHashMap<String, Integer>();
        state.players.forEach(player -> gains.put(player.actorId(), state.hitGains.getOrDefault(player.actorId(), 0)));
        gains.put(state.drawerActorId, drawerGain);
        state.scores.merge(
                state.drawerActorId,
                drawerGain,
                Integer::sum
        );
        state.roundScores = Map.copyOf(gains);
        state.phase = Phase.SUB_SETTLING;
        state.candidates = List.of();
        state.drawerCutTs = null;
        state.deadlineTs = now + REVEAL_MS;
        ObjectNode revealed = roundEvent("DRAW_ROUND_SETTLED", state)
                .put("selectedWord", state.selectedWord == null ? null : state.selectedWord.text())
                .put("drawerOffline", lostDrawer);
        revealed.set("roundScores", json.valueToTree(state.roundScores));
        revealed.set("scores", json.valueToTree(state.scores));
        var packets = new ArrayList<>(previous);
        packets.add(OutboundPacket.gameEvent(revealed));
        return new EngineDispatchResult(
                packets,
                List.of(timer(PHASE_NEXT, state.deadlineTs)),
                ROUND_TIMERS,
                null
        );
    }

    private EngineDispatchResult startNext(
            RoomContext room,
            DrawGuessState state,
            long now
    ) {
        int slotLimit = state.players.size() * state.maxRounds;
        if (state.nextSlot >= slotLimit) {
            return finish(state, false);
        }

        List<Participant> remaining = state.players.stream()
                .filter(player -> !state.forfeited.contains(player.actorId()))
                .toList();
        long online = remaining.stream().filter(player -> room.isSeatOnline(player.actorId())).count();
        if (online < 2) {
            return waitForPlayers(
                    room,
                    state,
                    remaining,
                    (int) (2 - online),
                    now
            );
        }

        while (state.nextSlot < slotLimit) {
            int slot = state.nextSlot++;
            String nextDrawer = state.players.get(slot % state.players.size()).actorId();
            if (!state.forfeited.contains(nextDrawer) && room.isSeatOnline(nextDrawer)) {
                room.advancePhase();
                return beginPicking(
                        state,
                        slot,
                        now
                );
            }
        }
        return finish(state, false);
    }

    private EngineDispatchResult waitForPlayers(
            RoomContext room,
            DrawGuessState state,
            List<Participant> remaining,
            int needed,
            long now
    ) {
        List<Long> deadlines = remaining.stream()
                .map(player -> room.seatGraceDeadline(player.actorId()))
                .filter(deadline -> deadline != null && deadline > now)
                .sorted(Comparator.reverseOrder())
                .toList();
        if (deadlines.size() < needed) {
            return finish(state, true);
        }

        if (state.phase != Phase.WAITING_FOR_PLAYERS) {
            room.advancePhase();
            state.resetRound();
            state.phase = Phase.WAITING_FOR_PLAYERS;
        }
        // 显示仍有可能凑满两人的最后时刻，座位判离回调会再次判断。
        state.deadlineTs = deadlines.get(needed - 1);
        ObjectNode waiting = event("DRAW_WAITING_FOR_PLAYERS").put("deadlineTs", state.deadlineTs);
        return new EngineDispatchResult(
                List.of(OutboundPacket.gameEvent(waiting)),
                List.of(),
                ROUND_TIMERS,
                null
        );
    }

    private EngineDispatchResult finish(DrawGuessState state, boolean tooFewPlayers) {
        state.phase = Phase.FINISHED;
        state.deadlineTs = null;
        EndType end = state.completedSubRounds == 0 ? EndType.INVALID
                : tooFewPlayers ? EndType.EARLY_END : EndType.NORMAL;
        var ordered = state.players.stream()
                .sorted(Comparator.comparingInt((Participant player) -> state.scores.get(player.actorId())).reversed())
                .toList();
        List<PlayerResult> results = new ArrayList<>();
        int rank = 1;
        int previousScore = state.scores.get(ordered.getFirst().actorId());
        for (Participant player : ordered) {
            int score = state.scores.get(player.actorId());
            if (score < previousScore) {
                rank = results.size() + 1;
            }
            previousScore = score;
            Outcome outcome = end == EndType.INVALID ? Outcome.DNF : rank == 1 ? Outcome.WIN : Outcome.LOSE;
            results.add(new PlayerResult(
                    player.seatNo(),
                    "PLAYER",
                    rank,
                    outcome,
                    score,
                    null,
                    null,
                    null,
                    null,
                    state.forfeited.contains(player.actorId())
            ));
        }
        ObjectNode summary = json.createObjectNode()
                .put("reason", tooFewPlayers ? "INSUFFICIENT_ONLINE_PLAYERS" : "ROUNDS_COMPLETED")
                .put("completedSubRounds", state.completedSubRounds);
        Settlement settlement = new Settlement(
                end,
                summary,
                results
        );
        return new EngineDispatchResult(
                List.of(),
                List.of(),
                Set.of(),
                settlement
        );
    }

    private int maxRounds(RoomContext room, int players) {
        return (int) room.ruleConfig().getOrDefault("maxRounds", players <= 3 ? 2 : 1);
    }

    private void requireWordStock(
            List<Word> stock,
            int players,
            int maxRounds
    ) {
        if (players < 2 || players > 6) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID, "画猜需要 2～6 位玩家");
        }
        if (stock.size() < 3 * players * maxRounds) {
            throw new BizException(ErrorCode.WORD_STOCK_INSUFFICIENT);
        }
    }

    private Set<String> onlineGuessers(RoomContext room, DrawGuessState state) {
        return state.playerNames.keySet().stream()
                .filter(id -> !id.equals(state.drawerActorId) && !state.forfeited.contains(id) && room.isSeatOnline(id))
                .collect(Collectors.toUnmodifiableSet());
    }

    private boolean allOnlineGuessersHit(RoomContext room, DrawGuessState state) {
        Set<String> guessers = onlineGuessers(room, state);
        return !guessers.isEmpty() && state.hitGains.keySet().containsAll(guessers);
    }

    private boolean sameRound(
            JsonNode payload,
            String key,
            int current
    ) {
        JsonNode value = payload.path(key);
        return value.isMissingNode()
                || (value.isIntegralNumber() && value.canConvertToInt() && value.intValue() == current);
    }

    private ObjectNode roundEvent(String type, DrawGuessState state) {
        return event(type)
                .put("roundNo", state.roundNo)
                .put("subRoundNo", state.subRoundNo)
                .put("drawerActorId", state.drawerActorId)
                .put("deadlineTs", state.deadlineTs);
    }

    private ObjectNode event(String type) {
        return json.createObjectNode().put("eventType", type);
    }

    private List<String> candidates(DrawGuessState state) {
        return state.candidates.stream().map(Word::text).toList();
    }

    private ScheduledTask timer(String key, long deadlineTs) {
        return new ScheduledTask(
                key,
                deadlineTs,
                key,
                null
        );
    }

    private EngineDispatchResult events(OutboundPacket packet) {
        return new EngineDispatchResult(List.of(packet), List.of(), Set.of(), null);
    }

    private DrawGuessState state(RoomContext room) {
        return (DrawGuessState) room.gameState();
    }

    static String normalizeGuess(String text) {
        return GUESS_EDGES.matcher(text).replaceAll("").toLowerCase(Locale.ROOT);
    }

    private BizException denied(String reason) {
        return new BizException(ErrorCode.GAME_ACTION_DENIED, reason);
    }
}

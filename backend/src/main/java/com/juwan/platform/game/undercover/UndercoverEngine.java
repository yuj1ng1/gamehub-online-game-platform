package com.juwan.platform.game.undercover;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.InputSanitizer;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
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
import com.juwan.platform.game.undercover.UndercoverMatcher.Faction;
import com.juwan.platform.game.undercover.UndercoverMatcher.Fixture;
import com.juwan.platform.game.undercover.UndercoverSnapshot.Ballot;
import com.juwan.platform.game.undercover.UndercoverSnapshot.PlayerView;
import com.juwan.platform.game.undercover.UndercoverSnapshot.Stage;
import com.juwan.platform.game.undercover.UndercoverSnapshot.VoteReveal;
import com.juwan.platform.game.undercover.UndercoverState.Phase;
import com.juwan.platform.game.undercover.UndercoverState.Player;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.juwan.platform.foundation.room.EngineDispatchResult.OutboundPacket.gameEvent;
import static com.juwan.platform.foundation.room.EngineDispatchResult.OutboundPacket.privateGameEvent;

/** 谁是卧底的发词、发言、投票与 PK 状态机，全程由房间锁串行。 */
@Component
public final class UndercoverEngine implements GameEngine {

    private static final String PHASE_TIMER = "undercover-phase";
    private static final String PHASE_TIMEOUT = "UNDERCOVER_PHASE_TIMEOUT";
    private static final String WATCH_HINT = "各玩家已拿词，正在推理中";
    private static final String TIMEOUT_SPEECH = "（超时未发言）";

    private final WordSnapshotProvider words;
    private final SensitiveWordDfaFilter sensitiveWords;
    private final boolean fixtureEnabled;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public UndercoverEngine(
            WordSnapshotProvider words,
            SensitiveWordDfaFilter sensitiveWords,
            @Value("${app.testing.fixture-enabled:false}") boolean fixtureEnabled
    ) {
        this.words = words;
        this.sensitiveWords = sensitiveWords;
        this.fixtureEnabled = fixtureEnabled;
    }

    @Override
    public GameCode gameCode() {
        return GameCode.UNDERCOVER;
    }

    /** 校验可用词对和实际席位，所有在座者的禁言状态由底座先复核。 */
    @Override
    public void verifyStart(RoomContext room) {
        if (words.undercoverEnabled().isEmpty()) {
            throw new BizException(ErrorCode.WORD_STOCK_INSUFFICIENT);
        }
        fixture(room);
    }

    @Override
    public GameInitResult initMatch(RoomContext room, MatchStartContext startCtx) {
        var deal = UndercoverMatcher.deal(
                room.seatNumbers(),
                undercoverCount(room),
                blankEnabled(room),
                words.undercoverEnabled(),
                fixture(room),
                random
        );
        UndercoverState state = new UndercoverState(startCtx, deal);
        state.deadlineTs = startCtx.startedAtTs() + 10_000;
        List<OutboundPacket> packets = new ArrayList<>();

        // 发词卡独立构造并逐一定向发送，私人载荷不含阵营字段。
        for (Player player : state.players.values()) {
            String word = wordFor(state, player);
            packets.add(privateGameEvent(
                    player.actorId(),
                    Map.of(
                            "eventType", "UNDERCOVER_WORD_DEALT",
                            "myWord", word,
                            "hasWord", !word.isEmpty()
                    )
            ));
        }
        for (String actorId : room.spectatorActorIds()) {
            packets.add(privateGameEvent(
                    actorId,
                    Map.of(
                            "eventType", "UNDERCOVER_WORD_DEALT",
                            "myWord", "",
                            "statusHint", WATCH_HINT
                    )
            ));
        }
        return new GameInitResult(
                state,
                new EngineDispatchResult(
                        packets,
                        List.of(phaseTask(state)),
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
        UndercoverState state = state(room);
        Player player = state.players.get(actorId);
        if (player == null || !player.alive || state.deadlineTs == null || nowMs >= state.deadlineTs) {
            throw denied("当前阶段无法操作");
        }
        JsonNode epoch = payload.path("phaseEpoch");
        if (!epoch.isMissingNode()
                && (!epoch.isIntegralNumber() || !epoch.canConvertToLong() || epoch.longValue() != room.phaseEpoch())) {
            throw denied("发言或投票阶段已更新");
        }

        long previousEpoch = room.phaseEpoch();
        List<OutboundPacket> packets = new ArrayList<>();
        Settlement settlement = switch (cmdType) {
            case "SUBMIT_SPEECH" -> {
                if (player != state.speaker || (state.phase != Phase.SPEAKING && state.phase != Phase.PK_SPEAKING)) {
                    throw denied("当前不是您的发言回合");
                }
                String content = InputSanitizer.sanitize(payload.path("content").textValue());
                if (content == null
                        || content.codePoints().allMatch(point -> Character.isWhitespace(point)
                                || Character.isSpaceChar(point))
                        || content.codePointCount(0, content.length()) > 60) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "发言须为 1～60 字");
                }
                recordSpeech(
                        state,
                        player,
                        sensitiveWords.mask(content)
                );
                advanceSpeech(
                        room,
                        state,
                        nowMs
                );
                yield null;
            }
            case "SUBMIT_VOTE" -> submitVote(
                    room,
                    state,
                    player,
                    payload,
                    nowMs,
                    packets
            );
            default -> throw denied("未知的卧底指令");
        };
        return dispatch(
                room,
                state,
                previousEpoch,
                packets,
                settlement
        );
    }

    @Override
    public EngineDispatchResult handleScheduledCommand(
            RoomContext room,
            String cmdType,
            JsonNode payload,
            long nowMs
    ) {
        UndercoverState state = state(room);
        if (!PHASE_TIMEOUT.equals(cmdType) || state.deadlineTs == null || nowMs < state.deadlineTs) {
            return EngineDispatchResult.empty();
        }

        long previousEpoch = room.phaseEpoch();
        List<OutboundPacket> packets = new ArrayList<>();
        Settlement settlement = switch (state.phase) {
            case READING_WORD -> {
                List<Player> living = state.livingPlayers();
                Player first = living.stream()
                        .filter(player -> Integer.valueOf(player.seatNo()).equals(state.deal.firstSpeakerSeat()))
                        .findFirst()
                        .orElseGet(() -> living.get(random.nextInt(living.size())));
                startSpeeches(
                        room,
                        state,
                        first,
                        nowMs
                );
                yield null;
            }
            case SPEAKING, PK_SPEAKING -> {
                recordSpeech(
                        state,
                        state.speaker,
                        TIMEOUT_SPEECH
                );
                advanceSpeech(
                        room,
                        state,
                        nowMs
                );
                yield null;
            }
            case VOTING, PK_VOTING -> revealVotes(
                    room,
                    state,
                    nowMs,
                    packets
            );
            case FINISHED -> null;
        };
        return dispatch(
                room,
                state,
                previousEpoch,
                packets,
                settlement
        );
    }

    @Override
    public Object buildSnapshotForViewer(
            RoomContext room,
            ViewerIdentity viewer,
            long nowMs
    ) {
        UndercoverState state = state(room);
        Player player = state.players.get(viewer.viewerActorId());
        boolean canRead = viewer.viewerRole() == ViewerIdentity.Role.SEATED_PLAYER
                && player != null && player.alive && state.phase != Phase.FINISHED;
        String word = canRead ? wordFor(state, player) : "";
        return new UndercoverSnapshot(
                gameCode(),
                room.matchNo(),
                stage(room, state),
                word,
                canRead ? !word.isEmpty() : null,
                canRead ? null : WATCH_HINT
        );
    }

    @Override
    public EngineDispatchResult onPlayerForfeit(
            RoomContext room,
            String actorId,
            ForfeitReason reason,
            long nowMs
    ) {
        UndercoverState state = state(room);
        Player player = state.players.get(actorId);
        // 投票淘汰已公告过。此后离房或超期只移除席位，保留被误投队友的阵营结算资格。
        if (player == null || !player.alive || player.forfeit || state.phase == Phase.FINISHED) {
            return EngineDispatchResult.empty();
        }

        long previousEpoch = room.phaseEpoch();
        List<OutboundPacket> packets = new ArrayList<>();
        player.forfeit = true;
        eliminate(
                room,
                player,
                reason.name(),
                packets
        );

        state.consecutivePeaceRounds = 0;
        state.roundHadForfeit = true;
        Set<Faction> winners = UndercoverMatcher.winners(state.players.values());
        Settlement settlement;
        if (!winners.isEmpty()) {
            settlement = settle(
                    state,
                    winners,
                    EndType.EARLY_END,
                    reason.name()
            );
        } else {
            settlement = resumeAfterForfeit(
                    room,
                    state,
                    player,
                    nowMs,
                    packets
            );
        }
        return dispatch(
                room,
                state,
                previousEpoch,
                packets,
                settlement
        );
    }

    private Settlement resumeAfterForfeit(
            RoomContext room,
            UndercoverState state,
            Player departed,
            long nowMs,
            List<OutboundPacket> packets
    ) {
        String actorId = departed.actorId();
        if (state.pkCandidates.contains(actorId)) {
            state.pkCandidates = state.pkCandidates.stream().filter(candidate -> !candidate.equals(actorId)).toList();
            if (state.pkCandidates.size() < 2) {
                // PK 少于两名候选时无法继续互投，直接从下一存活起始位开启新一轮。
                nextRound(
                        room,
                        state,
                        nowMs
                );
                return null;
            }
        }

        if (state.speaker == departed) {
            advanceSpeech(
                    room,
                    state,
                    nowMs
            );
        } else if (state.phase == Phase.VOTING || state.phase == Phase.PK_VOTING) {
            // 离场者及投向已离场席位的票不能影响裁决，后者以弃票保留已提交状态。
            state.votes.remove(actorId);
            state.votes.replaceAll((voter, target) -> actorId.equals(target) ? null : target);
            if (allVotesCast(state)) {
                return revealVotes(
                        room,
                        state,
                        nowMs,
                        packets
                );
            }
        }
        return null;
    }

    private Settlement submitVote(
            RoomContext room,
            UndercoverState state,
            Player player,
            JsonNode payload,
            long nowMs,
            List<OutboundPacket> packets
    ) {
        String voter = player.actorId();
        if (!state.eligibleVoters().contains(voter) || state.votes.containsKey(voter)) {
            throw denied("当前没有投票资格或已提交选票");
        }

        JsonNode choice = payload.path("targetActorId");
        if (!choice.isNull() && !choice.isTextual()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "投票目标须为玩家标识或 null");
        }
        String target = choice.textValue();
        if (target != null) {
            Player candidate = state.players.get(target);
            if (target.equals(voter) || candidate == null || !candidate.alive
                    || (state.phase == Phase.PK_VOTING && !state.pkCandidates.contains(target))) {
                throw denied("不能投给自己、出局者或非 PK 候选人");
            }
        }

        state.votes.put(voter, target);
        return allVotesCast(state) ? revealVotes(
                room,
                state,
                nowMs,
                packets
        ) : null;
    }

    private boolean allVotesCast(UndercoverState state) {
        return state.votes.keySet().containsAll(state.eligibleVoters());
    }

    private Settlement revealVotes(
            RoomContext room,
            UndercoverState state,
            long nowMs,
            List<OutboundPacket> packets
    ) {
        boolean pk = state.phase == Phase.PK_VOTING;
        List<Ballot> ballots = state.eligibleVoters().stream()
                .map(voter -> new Ballot(voter, state.votes.get(voter)))
                .toList();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Ballot ballot : ballots) {
            if (ballot.target() != null) {
                counts.merge(
                        ballot.target(),
                        1,
                        Integer::sum
                );
            }
        }
        state.lastVoteReveal = new VoteReveal(
                state.roundNo,
                pk,
                ballots,
                Map.copyOf(counts)
        );
        packets.add(gameEvent(Map.of(
                "eventType", "UNDERCOVER_VOTES_REVEALED",
                "roundNo", state.roundNo,
                "pk", pk,
                "votes", ballots,
                "voteCounts", Map.copyOf(counts)
        )));

        int highest = counts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        List<Player> leaders = state.livingPlayers().stream()
                .filter(player -> highest > 0 && counts.getOrDefault(player.actorId(), 0) == highest)
                .toList();
        if (leaders.size() == 1) {
            eliminate(
                    room,
                    leaders.getFirst(),
                    "VOTED_OUT",
                    packets
            );
            state.consecutivePeaceRounds = 0;
            Set<Faction> winners = UndercoverMatcher.winners(state.players.values());
            if (!winners.isEmpty()) {
                return settle(
                        state,
                        winners,
                        EndType.NORMAL,
                        "FACTION_WON"
                );
            }
            nextRound(
                    room,
                    state,
                    nowMs
            );
            return null;
        }
        if (!pk && leaders.size() > 1) {
            state.pkCandidates = leaders.stream().map(Player::actorId).toList();
            state.votes.clear();
            enterPhase(
                    room,
                    state,
                    Phase.PK_SPEAKING,
                    leaders.getFirst(),
                    nowMs
            );
            return null;
        }

        // 连续三轮无人出局时结束，避免全员弃票或反复平票让房间无限挂起。
        if (!state.roundHadForfeit && ++state.consecutivePeaceRounds >= 3) {
            return settle(
                    state,
                    Set.of(),
                    EndType.INVALID,
                    "THREE_PEACE_ROUNDS"
            );
        }
        nextRound(
                room,
                state,
                nowMs
        );
        return null;
    }

    private void eliminate(
            RoomContext room,
            Player player,
            String reason,
            List<OutboundPacket> packets
    ) {
        player.alive = false;
        room.markEliminated(player.actorId());

        // 玩家转入旁观投递范围，仅公开已出局的阵营，底词留在结算摘要。
        packets.add(gameEvent(Map.of(
                "eventType", "UNDERCOVER_PLAYER_ELIMINATED",
                "actorId", player.actorId(),
                "seatNo", player.seatNo(),
                "role", player.faction,
                "forfeit", player.forfeit,
                "reason", reason
        )));
    }

    private void recordSpeech(
            UndercoverState state,
            Player speaker,
            String content
    ) {
        if (state.phase == Phase.PK_SPEAKING) {
            speaker.pkSpeech = content;
        } else {
            speaker.speech = content;
        }
    }

    private void advanceSpeech(
            RoomContext room,
            UndercoverState state,
            long nowMs
    ) {
        boolean pk = state.phase == Phase.PK_SPEAKING;
        var remaining = state.livingPlayers().stream();
        Player next = pk
                ? remaining.filter(player -> state.pkCandidates.contains(player.actorId()) && player.pkSpeech == null)
                        .findFirst().orElse(null)
                : remaining.filter(player -> player.speech == null)
                        .min(Comparator.<Player, Boolean>comparing(player -> player.seatNo() < state.firstSpeakerSeat)
                                .thenComparingInt(Player::seatNo))
                        .orElse(null);

        Phase nextPhase = next != null ? state.phase : pk ? Phase.PK_VOTING : Phase.VOTING;
        enterPhase(
                room,
                state,
                nextPhase,
                next,
                nowMs
        );
    }

    private void nextRound(
            RoomContext room,
            UndercoverState state,
            long nowMs
    ) {
        state.roundNo++;
        state.roundHadForfeit = false;
        state.votes.clear();
        state.pkCandidates = List.of();
        for (Player player : state.players.values()) {
            player.speech = null;
            player.pkSpeech = null;
        }
        List<Player> living = state.livingPlayers();
        Player first = living.stream()
                .filter(player -> player.seatNo() > state.firstSpeakerSeat)
                .findFirst().orElse(living.getFirst());
        startSpeeches(
                room,
                state,
                first,
                nowMs
        );
    }

    private void startSpeeches(
            RoomContext room,
            UndercoverState state,
            Player first,
            long nowMs
    ) {
        state.firstSpeakerSeat = first.seatNo();
        enterPhase(
                room,
                state,
                Phase.SPEAKING,
                first,
                nowMs
        );
    }

    private void enterPhase(
            RoomContext room,
            UndercoverState state,
            Phase phase,
            Player speaker,
            long nowMs
    ) {
        long duration = switch (phase) {
            case SPEAKING -> 45_000;
            case VOTING -> 20_000;
            case PK_SPEAKING -> 25_000;
            case PK_VOTING -> 15_000;
            default -> throw new IllegalStateException("无法进入该卧底阶段");
        };
        // 同为发言阶段也须更新纪元，防止上一座发言超时误推进当前座。
        room.advancePhase();
        state.phase = phase;
        state.speaker = speaker;
        state.deadlineTs = nowMs + duration;
    }

    private Settlement settle(
            UndercoverState state,
            Set<Faction> winners,
            EndType endType,
            String reason
    ) {
        state.phase = Phase.FINISHED;
        state.deadlineTs = null;
        state.speaker = null;
        state.votes.clear();
        var summary = JsonNodeFactory.instance.objectNode();
        summary.put("reason", reason);
        summary.put("civilianWord", state.deal.civilianWord());
        summary.put("undercoverWord", state.deal.undercoverWord());
        var factions = summary.putArray("winningFactions");
        winners.stream().sorted().forEach(faction -> factions.add(faction.name()));
        List<PlayerResult> results = state.players.values().stream()
                .map(player -> {
                    boolean win = !player.forfeit && winners.contains(player.faction);
                    Outcome outcome = win ? Outcome.WIN : Outcome.LOSE;
                    return new PlayerResult(
                            player.seatNo(),
                            player.faction.name(),
                            winners.isEmpty() ? 0 : win ? 1 : 2,
                            endType == EndType.INVALID ? Outcome.DNF : outcome,
                            0,
                            null,
                            null,
                            null,
                            null,
                            player.forfeit
                    );
                })
                .toList();
        return new Settlement(
                endType,
                summary,
                results
        );
    }

    private EngineDispatchResult dispatch(
            RoomContext room,
            UndercoverState state,
            long previousEpoch,
            List<OutboundPacket> packets,
            Settlement settlement
    ) {
        packets.add(gameEvent(Map.of(
                "eventType", "UNDERCOVER_STAGE_UPDATED",
                "stage", stage(room, state)
        )));
        List<ScheduledTask> tasks = settlement == null && room.phaseEpoch() != previousEpoch
                ? List.of(phaseTask(state)) : List.of();
        return new EngineDispatchResult(
                packets,
                tasks,
                Set.of(),
                settlement
        );
    }

    private ScheduledTask phaseTask(UndercoverState state) {
        return new ScheduledTask(
                PHASE_TIMER,
                state.deadlineTs,
                PHASE_TIMEOUT,
                NullNode.getInstance()
        );
    }

    private Stage stage(RoomContext room, UndercoverState state) {
        List<String> voters = state.eligibleVoters();
        List<PlayerView> players = state.players.values().stream()
                .map(player -> new PlayerView(
                        player.seatNo(),
                        player.actorId(),
                        player.participant.nickname(),
                        player.participant.avatarCode(),
                        player.alive,
                        voters.contains(player.actorId()) && state.votes.containsKey(player.actorId()),
                        player.speech,
                        player.pkSpeech,
                        player.alive ? null : player.faction
                ))
                .toList();
        return new Stage(
                state.phase,
                state.deadlineTs,
                room.phaseEpoch(),
                state.roundNo,
                state.speaker == null ? null : state.speaker.seatNo(),
                players,
                state.pkCandidates,
                voters,
                state.lastVoteReveal,
                state.consecutivePeaceRounds
        );
    }

    private String wordFor(UndercoverState state, Player player) {
        return switch (player.faction) {
            case CIVILIAN -> state.deal.civilianWord();
            case UNDERCOVER -> state.deal.undercoverWord();
            case BLANK -> "";
        };
    }

    private Fixture fixture(RoomContext room) {
        // 即使房间已有夹具，部署开关关闭时也不得按固定词对或席位发词。
        JsonNode config = fixtureEnabled ? room.testFixture() : MissingNode.getInstance();
        return Fixture.read(
                config,
                room.seatNumbers(),
                undercoverCount(room),
                blankEnabled(room)
        );
    }

    private int undercoverCount(RoomContext room) {
        return (int) room.ruleConfig().getOrDefault("undercoverCount", 1);
    }

    private boolean blankEnabled(RoomContext room) {
        return (boolean) room.ruleConfig().getOrDefault("enableBlankRole", false);
    }

    private UndercoverState state(RoomContext room) {
        return (UndercoverState) room.gameState();
    }

    private BizException denied(String detail) {
        return new BizException(ErrorCode.GAME_ACTION_DENIED, detail);
    }
}

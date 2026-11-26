package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.room.MatchSettledEvent.EndType;
import com.juwan.platform.foundation.room.MatchSettledEvent.Outcome;
import com.juwan.platform.foundation.room.MatchSettledEvent.PlayerResult;
import com.juwan.platform.foundation.room.MatchSettledEvent.Settlement;
import com.juwan.platform.foundation.room.MatchStartContext.Participant;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 从冻结参赛名单与可公开的终局数据生成客户端结算消息。 */
record MatchSettlementView(
        UUID roomInstanceId,
        GameCode gameCode,
        String matchNo,
        EndType endType,
        boolean isValidMatch,
        String winnerActorId,
        Map<String, Outcome> outcomeByActor,
        List<Standing> standings,
        JsonNode winningLine,
        Integer stepCount,
        String reason,
        @JsonInclude(JsonInclude.Include.NON_NULL) String civilianWord,
        @JsonInclude(JsonInclude.Include.NON_NULL) String undercoverWord,
        @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode winningFactions,
        @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode paceComparison
) {

    static MatchSettlementView from(RoomContext room, Settlement settlement) {
        Map<Integer, Participant> bySeat = room.match.participants().stream()
                .collect(Collectors.toMap(Participant::seatNo, Function.identity()));
        List<Standing> standings = settlement.results().stream()
                .sorted(Comparator.comparingInt(PlayerResult::rankNo).thenComparingInt(PlayerResult::seatNo))
                .map(result -> standing(bySeat.get(result.seatNo()), result))
                .toList();
        Map<String, Outcome> outcomes = new LinkedHashMap<>();
        standings.forEach(standing -> outcomes.put(standing.actorId(), standing.outcome()));
        List<String> winners = standings.stream()
                .filter(standing -> standing.outcome() == Outcome.WIN)
                .map(Standing::actorId)
                .toList();
        JsonNode summary = settlement.summary();
        if (summary == null) {
            summary = JsonNodeFactory.instance.objectNode();
        }
        return new MatchSettlementView(
                room.roomInstanceId,
                room.gameCode,
                room.matchNo(),
                settlement.endType(),
                settlement.endType() != EndType.INVALID,
                winners.size() == 1 ? winners.getFirst() : null,
                Map.copyOf(outcomes),
                standings,
                summary.path("winningLine").isArray()
                        ? summary.path("winningLine")
                        : JsonNodeFactory.instance.arrayNode(),
                summary.has("stepCount") ? summary.path("stepCount").intValue() : null,
                summary.path("reason").asText(null),
                room.gameCode == GameCode.UNDERCOVER ? summary.path("civilianWord").asText(null) : null,
                room.gameCode == GameCode.UNDERCOVER ? summary.path("undercoverWord").asText(null) : null,
                room.gameCode == GameCode.UNDERCOVER ? summary.get("winningFactions") : null,
                room.gameCode == GameCode.MINESWEEPER ? summary.get("paceComparison") : null
        );
    }

    private static Standing standing(Participant participant, PlayerResult result) {
        return new Standing(
                participant.seatNo(),
                participant.actorId(),
                participant.nickname(),
                participant.avatarCode(),
                participant.platformRole(),
                result.inGameRole(),
                result.rankNo(),
                result.outcome(),
                result.scoreValue(),
                result.forfeit(),
                result.durationScoreMs(),
                result.mineHits(),
                result.actualFinishMs()
        );
    }

    /** 单行排名保留开局时的公开资料，已退房玩家也能出现在结算中。 */
    record Standing(
            int seatNo,
            String actorId,
            String nickname,
            String avatarCode,
            Role platformRole,
            String inGameRole,
            int rankNo,
            Outcome outcome,
            int scoreValue,
            boolean forfeit,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer durationScoreMs,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer mineHits,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer actualFinishMs
    ) {
    }
}

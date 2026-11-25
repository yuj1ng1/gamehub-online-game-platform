package com.juwan.platform.game.drawguess;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.game.drawguess.DrawGuessState.Phase;

import java.util.List;
import java.util.Map;

/** 画猜视角快照，由引擎显式控制候选词和谜底字段。 */
record DrawGuessSnapshot(
        GameCode gameCode,
        String matchNo,
        Phase phase,
        int roundNo,
        int subRoundNo,
        int maxRounds,
        int playerCount,
        String drawerActorId,
        Long deadlineTs,
        @JsonInclude(JsonInclude.Include.ALWAYS) List<String> candidateWords,
        @JsonInclude(JsonInclude.Include.ALWAYS) String selectedWord,
        Integer wordLength,
        String hintCategory,
        Map<String, String> playerNames,
        Map<String, Integer> scores,
        List<String> guessedActorIds,
        Map<String, Integer> roundScores,
        List<int[]> strokeStack,
        int totalReceivedPoints,
        int lastStrokeId
) {
}

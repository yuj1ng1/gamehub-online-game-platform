package com.juwan.platform.game.undercover;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.game.undercover.UndercoverMatcher.Faction;
import com.juwan.platform.game.undercover.UndercoverState.Phase;

import java.util.List;
import java.util.Map;

/** 只包含本人发词卡及公开舞台信息，观战和淘汰视角永远得到空词。 */
record UndercoverSnapshot(
        GameCode gameCode,
        String matchNo,
        Stage stage,
        String myWord,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean hasWord,
        @JsonInclude(JsonInclude.Include.NON_NULL) String statusHint
) {

    /** 公共阶段状态只公开投票进度，目标需要等到统一亮票。 */
    record Stage(
            Phase phase,
            Long deadlineTs,
            long phaseEpoch,
            int roundNo,
            Integer currentSpeakerSeat,
            List<PlayerView> players,
            List<String> pkCandidateActorIds,
            List<String> eligibleVoterActorIds,
            VoteReveal lastVoteReveal,
            int consecutivePeaceRounds
    ) {
    }

    record PlayerView(
            int seatNo,
            String actorId,
            String nickname,
            String avatarCode,
            boolean alive,
            boolean voted,
            String speech,
            String pkSpeech,
            @JsonInclude(JsonInclude.Include.NON_NULL) Faction eliminatedRole
    ) {
    }

    record VoteReveal(
            int roundNo,
            boolean pk,
            List<Ballot> votes,
            Map<String, Integer> voteCounts
    ) {
    }

    record Ballot(String voter, String target) {
    }
}

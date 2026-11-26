package com.juwan.platform.game.undercover;

import com.juwan.platform.foundation.room.MatchStartContext;
import com.juwan.platform.foundation.room.MatchStartContext.Participant;
import com.juwan.platform.game.undercover.UndercoverMatcher.Deal;
import com.juwan.platform.game.undercover.UndercoverMatcher.Faction;
import com.juwan.platform.game.undercover.UndercoverSnapshot.VoteReveal;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 房间锁保护的发言、投票与底词状态。所有持久化和网络视图都从这里显式投影。 */
final class UndercoverState {

    final Deal deal;
    final Map<String, Player> players = new LinkedHashMap<>();
    // value 为 null 表示已投弃票，缺少键才表示尚未提交。
    final Map<String, String> votes = new LinkedHashMap<>();

    Phase phase = Phase.READING_WORD;
    Long deadlineTs;
    int roundNo = 1;
    int firstSpeakerSeat = -1;
    Player speaker;
    List<String> pkCandidates = List.of();
    VoteReveal lastVoteReveal;
    int consecutivePeaceRounds;
    boolean roundHadForfeit;

    UndercoverState(MatchStartContext start, Deal deal) {
        this.deal = deal;
        start.participants().stream()
                .sorted(Comparator.comparingInt(Participant::seatNo))
                .forEach(participant -> players.put(
                        participant.actorId(),
                        new Player(participant, deal.factionAt(participant.seatNo()))
                ));
    }

    List<Player> livingPlayers() {
        return players.values().stream().filter(player -> player.alive).toList();
    }

    List<String> eligibleVoters() {
        if (phase != Phase.VOTING && phase != Phase.PK_VOTING) {
            return List.of();
        }

        List<String> living = livingPlayers().stream().map(Player::actorId).toList();
        if (phase == Phase.VOTING) {
            return living;
        }

        List<String> audience = living.stream().filter(actor -> !pkCandidates.contains(actor)).toList();
        return audience.isEmpty() ? living : audience;
    }

    enum Phase {
        READING_WORD,
        SPEAKING,
        VOTING,
        PK_SPEAKING,
        PK_VOTING,
        FINISHED
    }

    static final class Player {

        final Participant participant;
        final Faction faction;
        boolean alive = true;
        boolean forfeit;
        String speech;
        String pkSpeech;

        Player(Participant participant, Faction faction) {
            this.participant = participant;
            this.faction = faction;
        }

        String actorId() {
            return participant.actorId();
        }

        int seatNo() {
            return participant.seatNo();
        }
    }
}

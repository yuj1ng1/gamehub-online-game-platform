package com.juwan.platform.game.drawguess;

import com.juwan.platform.foundation.room.MatchStartContext.Participant;
import com.juwan.platform.game.drawguess.WordSnapshotProvider.Word;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 局内词库、轮转、计分与画板状态，仅在房间锁内访问。 */
final class DrawGuessState {

    final List<Participant> players;
    final int maxRounds;
    final Deque<Word> unusedWords;
    final Map<String, String> playerNames = new LinkedHashMap<>();
    final Map<String, Integer> scores = new LinkedHashMap<>();
    final Set<String> forfeited = new HashSet<>();
    final Map<String, Integer> hitGains = new LinkedHashMap<>();

    int nextSlot;
    int roundNo;
    int subRoundNo;
    int completedSubRounds;
    Phase phase;
    String drawerActorId;
    List<Word> candidates = List.of();
    Word selectedWord;
    String normalizedAnswer;
    String hintCategory;
    Set<String> startingGuessers = Set.of();
    Map<String, Integer> roundScores = Map.of();
    DrawGuessCanvas canvas = new DrawGuessCanvas();
    Long deadlineTs;
    Long drawerCutTs;

    DrawGuessState(
            List<Participant> players,
            int maxRounds,
            List<Word> shuffled
    ) {
        this.players = players;
        this.maxRounds = maxRounds;
        unusedWords = new ArrayDeque<>(shuffled);
        for (Participant player : players) {
            playerNames.put(player.actorId(), player.nickname());
            scores.put(player.actorId(), 0);
        }
    }

    /** 等待重连时保留总分和待轮转下标，当前作画已结束。 */
    enum Phase {
        PICKING_WORD,
        DRAWING,
        SUB_SETTLING,
        WAITING_FOR_PLAYERS,
        FINISHED
    }

    boolean inActiveRound() {
        return phase == Phase.PICKING_WORD || phase == Phase.DRAWING;
    }

    void resetRound() {
        drawerActorId = null;
        candidates = List.of();
        selectedWord = null;
        normalizedAnswer = null;
        hintCategory = null;
        startingGuessers = Set.of();
        hitGains.clear();
        roundScores = Map.of();
        canvas = new DrawGuessCanvas();
        drawerCutTs = null;
    }
}

package com.juwan.platform.game.minesweeper;

import com.juwan.platform.foundation.room.MatchStartContext;
import com.juwan.platform.foundation.room.MatchStartContext.Participant;
import com.juwan.platform.game.minesweeper.BoardGenerator.Board;
import com.juwan.platform.game.minesweeper.MinesweeperSnapshot.Progress;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** 共享雷图和互不干扰的选手盘面。所有后续读取及变更由房间锁保护。 */
final class MinesweeperState {

    static final int HIT_PENALTY_MS = 15_000;
    static final int PROGRESS_INTERVAL_MS = 300;

    final Board board;
    final long startedAtTs;
    final Map<String, Racer> racers = new LinkedHashMap<>();
    long deadlineTs;
    long nextSampleTs;
    Long progressFlushTs;
    boolean sprint;
    boolean ended;

    MinesweeperState(Board board, MatchStartContext start) {
        this.board = board;
        startedAtTs = start.startedAtTs();
        deadlineTs = startedAtTs + board.difficulty.timeLimitMs;
        nextSampleTs = startedAtTs + PaceTracker.SAMPLE_INTERVAL_MS;
        for (Participant participant : start.participants()) {
            racers.put(
                    participant.actorId(),
                    new Racer(
                            participant,
                            board,
                            startedAtTs
                    )
            );
        }
    }

    int elapsed(long nowMs) {
        return (int) Math.max(0, Math.min(deadlineTs, nowMs) - startedAtTs);
    }

    Progress progress(Racer racer, long nowMs) {
        int totalSafe = board.difficulty.safeCount();
        return new Progress(
                racer.participant.actorId(),
                racer.revealedSafeCount,
                totalSafe,
                PaceTracker.progressPct(racer.revealedSafeCount, totalSafe),
                Math.max(0, board.difficulty.mineCount - racer.flagCount - racer.mineHits),
                racer.mineHits,
                racer.statusAt(nowMs),
                racer.endedAtMs != null ? racer.endedAtMs : elapsed(nowMs),
                racer.activeFreeze(nowMs)
        );
    }

    enum CellState {
        HIDDEN,
        FLAGGED,
        REVEALED_SAFE,
        EXPLODED_LOCKED
    }

    enum Status {
        RACING,
        FROZEN,
        FINISHED,
        DNF
    }

    static final class Racer {

        final Participant participant;
        final CellState[] cells;
        final PaceTracker pace;
        int revealedSafeCount;
        int flagCount;
        int mineHits;
        boolean protectionAvailable = true;
        Status status = Status.RACING;
        Long freezeUntilTs;
        Integer endedAtMs;
        boolean forfeit;
        boolean progressDirty;
        long lastProgressTs;

        Racer(
                Participant participant,
                Board board,
                long startedAtTs
        ) {
            this.participant = participant;
            cells = new CellState[board.difficulty.size * board.difficulty.size];
            Arrays.fill(cells, CellState.HIDDEN);
            pace = new PaceTracker(board.difficulty.safeCount());
            lastProgressTs = startedAtTs - PROGRESS_INTERVAL_MS;
        }

        Status statusAt(long nowMs) {
            return activeFreeze(nowMs) == null ? status : Status.FROZEN;
        }

        Long activeFreeze(long nowMs) {
            return status == Status.RACING && freezeUntilTs != null && nowMs < freezeUntilTs
                    ? freezeUntilTs : null;
        }

        Integer durationScoreMs() {
            return status == Status.FINISHED ? endedAtMs + mineHits * HIT_PENALTY_MS : null;
        }

        void end(Status result, int elapsedMs) {
            status = result;
            endedAtMs = elapsedMs;
            freezeUntilTs = null;
            pace.sample(revealedSafeCount, elapsedMs);
            progressDirty = true;
        }
    }
}

package com.juwan.platform.game.minesweeper;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.game.minesweeper.BoardGenerator.Difficulty;
import com.juwan.platform.game.minesweeper.MinesweeperState.CellState;
import com.juwan.platform.game.minesweeper.MinesweeperState.Status;

import java.util.List;
import java.util.Map;

/** 只给本人附带盘面及起手位置，观战端仅使用聚合进度。 */
record MinesweeperSnapshot(
        GameCode gameCode,
        String matchNo,
        Difficulty difficulty,
        int rows,
        int cols,
        Long deadlineTs,
        boolean sprint,
        Map<String, String> playerNames,
        List<Progress> progress,
        @JsonInclude(JsonInclude.Include.NON_NULL) PersonalBoard myBoard
) {

    record PersonalBoard(
            int startX,
            int startY,
            boolean firstRevealProtectionAvailable,
            List<List<Cell>> cells
    ) {
    }

    record Cell(
            CellState state,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer number
    ) {
    }

    record CellChange(
            int x,
            int y,
            CellState state,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer number
    ) {
    }

    /** 不携带雷图、坐标或随机种子的公开竞速信息。 */
    record Progress(
            String actorId,
            int revealedSafeCount,
            int totalSafeCount,
            double progressPct,
            int remainingMines,
            int mineHits,
            Status status,
            int elapsedMs,
            Long freezeUntilTs
    ) {
    }
}

package com.juwan.platform.social.stats;

import com.juwan.platform.foundation.room.GameCode;

/** 五张榜单的公开路径枚举和对应的游戏统计维度。 */
public enum BoardType {

    GOMOKU(GameCode.GOMOKU),
    DRAW_GUESS(GameCode.DRAW_GUESS),
    UNDERCOVER(GameCode.UNDERCOVER),
    MINESWEEPER_BEGINNER(GameCode.MINESWEEPER),
    MINESWEEPER_INTERMEDIATE(GameCode.MINESWEEPER);

    private final GameCode gameCode;

    BoardType(GameCode gameCode) {
        this.gameCode = gameCode;
    }

    public GameCode gameCode() {
        return gameCode;
    }
}

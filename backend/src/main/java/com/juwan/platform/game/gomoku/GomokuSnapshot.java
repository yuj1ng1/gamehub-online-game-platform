package com.juwan.platform.game.gomoku;

import com.juwan.platform.foundation.room.GameCode;

import java.util.List;
import java.util.Map;

/** 对在座、观战和重连统一公开的五子棋棋面与行动状态。 */
public record GomokuSnapshot(
        GameCode gameCode,
        String matchNo,
        int[][] board,
        int stepCount,
        Move lastMove,
        String blackActorId,
        String whiteActorId,
        Color currentTurnColor,
        Long turnDeadlineTs,
        int stepLimitSec,
        Map<String, Integer> undoRemain,
        Map<String, Integer> drawRemain,
        Negotiation pendingNegotiation,
        List<int[]> winningLine
) {

    /** 棋盘与协议使用相同的黑白执子编号。 */
    public enum Color {
        BLACK(1),
        WHITE(2);

        final int cell;

        Color(int cell) {
            this.cell = cell;
        }

        Color opposite() {
            return this == BLACK ? WHITE : BLACK;
        }
    }

    /** 棋步的序号从 1 起，坐标从 0 起。 */
    public record Move(
            int stepNo,
            Color color,
            int x,
            int y
    ) {
    }

    /** 协商双方以服务端截止时间和请求编号核对响应。 */
    public record Negotiation(
            String requestId,
            Kind kind,
            String fromActorId,
            long expireTs
    ) {
    }

    /** 五子棋协商类型。 */
    public enum Kind {
        UNDO,
        DRAW
    }
}

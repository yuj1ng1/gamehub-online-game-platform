package com.juwan.platform.game.gomoku;

import com.juwan.platform.game.gomoku.GomokuSnapshot.Color;
import com.juwan.platform.game.gomoku.GomokuSnapshot.Move;
import com.juwan.platform.game.gomoku.GomokuSnapshot.Negotiation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 局内棋面与协商配额，仅在所属房间锁内读写。 */
final class GomokuState {

    static final int BOARD_SIZE = 15;
    static final int REQUEST_LIMIT = 2;
    private static final int[][] DIRECTIONS = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};

    final int[][] board = new int[BOARD_SIZE][BOARD_SIZE];
    final List<Move> history = new ArrayList<>();
    final Assignment assignment;
    final int stepLimitSec;
    final Map<String, Integer> undoRemain = new HashMap<>();
    final Map<String, Integer> drawRemain = new HashMap<>();
    final Set<String> offlineActors = new HashSet<>();

    Color turn = Color.BLACK;
    long turnDeadlineTs;
    Negotiation negotiation;
    int negotiationStepCount;
    List<int[]> winningLine = List.of();
    boolean finished;

    GomokuState(
            Assignment assignment,
            int stepLimitSec,
            long now
    ) {
        this.assignment = assignment;
        this.stepLimitSec = stepLimitSec;
        undoRemain.put(assignment.blackActorId(), REQUEST_LIMIT);
        undoRemain.put(assignment.whiteActorId(), REQUEST_LIMIT);
        drawRemain.putAll(undoRemain);
        resetTurnDeadline(now);
    }

    String actorFor(Color color) {
        return color == Color.BLACK ? assignment.blackActorId() : assignment.whiteActorId();
    }

    String opponentOf(String actorId) {
        return assignment.blackActorId().equals(actorId) ? assignment.whiteActorId() : assignment.blackActorId();
    }

    void resetTurnDeadline(long now) {
        turnDeadlineTs = now + stepLimitSec * 1000L;
    }

    Move lastMove() {
        return history.isEmpty() ? null : history.getLast();
    }

    int[][] copyBoard() {
        return Arrays.stream(board).map(int[]::clone).toArray(int[][]::new);
    }

    static boolean onBoard(int x, int y) {
        return x >= 0 && x < BOARD_SIZE && y >= 0 && y < BOARD_SIZE;
    }

    List<int[]> lineThrough(Move move) {
        for (int[] direction : DIRECTIONS) {
            var line = new ArrayDeque<int[]>();
            line.add(new int[]{move.x(), move.y()});
            collectLine(
                    move,
                    direction[0],
                    direction[1],
                    line,
                    false
            );
            collectLine(
                    move,
                    -direction[0],
                    -direction[1],
                    line,
                    true
            );
            if (line.size() >= 5) {
                return List.copyOf(line);
            }
        }
        return List.of();
    }

    private void collectLine(
            Move move,
            int dx,
            int dy,
            ArrayDeque<int[]> line,
            boolean prepend
    ) {
        int x = move.x() + dx;
        int y = move.y() + dy;
        while (onBoard(x, y) && board[x][y] == move.color().cell) {
            if (prepend) {
                line.addFirst(new int[]{x, y});
            } else {
                line.addLast(new int[]{x, y});
            }
            x += dx;
            y += dy;
        }
    }

    /** 房间只在局间保留这份原席执子信息。 */
    record Assignment(
            String seat0ActorId,
            String seat1ActorId,
            String blackActorId,
            String whiteActorId
    ) {
    }
}

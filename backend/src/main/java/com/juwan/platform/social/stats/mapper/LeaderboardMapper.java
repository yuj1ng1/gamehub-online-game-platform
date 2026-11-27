package com.juwan.platform.social.stats.mapper;

import com.juwan.platform.social.stats.BoardType;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.SelectProvider;

import java.util.List;

/** Top 50 与榜外本人排名共用相同门槛及排序，SQL 片段只来自固定枚举。 */
@Mapper
public interface LeaderboardMapper {

    @SelectProvider(type = Queries.class, method = "top")
    List<RankRow> top(@Param("board") BoardType board);

    @SelectProvider(type = Queries.class, method = "personal")
    RankRow personal(@Param("board") BoardType board, @Param("userId") long userId);

    record RankRow(
            long rank,
            long userId,
            String nickname,
            String avatarCode,
            int validMatches,
            int winMatches,
            double metric
    ) {
    }

    /** 统一生成窗口排名，核算成绩与达成时刻均相同时以 ID 保持稳定。 */
    final class Queries {

        private static final String WIN_RATE = "(CAST(s.win_matches AS DECIMAL(38, 22)) / s.valid_matches)";

        private Queries() {
        }

        public static String top(@Param("board") BoardType board) {
            return ranked(board) + " ORDER BY rank_no LIMIT 50";
        }

        public static String personal(@Param("board") BoardType board) {
            return "SELECT rank_no, user_id, nickname, avatar_code, valid_matches, win_matches, metric FROM ("
                    + ranked(board) + ") ranked WHERE user_id = #{userId}";
        }

        private static String ranked(BoardType board) {
            String metric = switch (board) {
                case GOMOKU -> WIN_RATE + " * 100";
                case DRAW_GUESS -> "s.total_score";
                case UNDERCOVER -> "s.win_matches";
                case MINESWEEPER_BEGINNER -> "s.best_beginner_ms";
                case MINESWEEPER_INTERMEDIATE -> "s.best_intermediate_ms";
            };
            String threshold = switch (board) {
                case GOMOKU -> "s.valid_matches >= 10";
                case DRAW_GUESS -> "s.total_score > 0";
                case UNDERCOVER -> "s.win_matches >= 3";
                case MINESWEEPER_BEGINNER -> "s.best_beginner_ms IS NOT NULL";
                case MINESWEEPER_INTERMEDIATE -> "s.best_intermediate_ms IS NOT NULL";
            };
            String order = switch (board) {
                case GOMOKU -> WIN_RATE + " DESC, s.win_matches DESC";
                case DRAW_GUESS -> "s.total_score DESC, s.valid_matches ASC";
                case UNDERCOVER -> "s.win_matches DESC, " + WIN_RATE + " DESC";
                case MINESWEEPER_BEGINNER -> "s.best_beginner_ms ASC, s.best_beginner_at ASC";
                case MINESWEEPER_INTERMEDIATE -> "s.best_intermediate_ms ASC, s.best_intermediate_at ASC";
            };
            return """
                    SELECT ROW_NUMBER() OVER (ORDER BY %s, s.user_id ASC) AS rank_no,
                           s.user_id, u.nickname, u.avatar_code, s.valid_matches, s.win_matches, %s AS metric
                    FROM user_game_stats s
                    JOIN sys_user u ON u.id = s.user_id AND u.role = 'USER'
                    WHERE s.game_code = '%s' AND %s
                    """.formatted(
                    order,
                    metric,
                    board.gameCode().name(),
                    threshold
            );
        }
    }
}

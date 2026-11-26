package com.juwan.platform.social.stats.mapper;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.juwan.platform.foundation.room.GameCode;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/** 累计计数和扫雷最佳成绩由数据库在同一行更新中原子维护。 */
@Mapper
public interface GameStatsMapper {

    @Insert("""
            INSERT INTO user_game_stats (
              user_id, game_code, valid_matches, win_matches, draw_matches, forfeit_matches, total_score,
              best_beginner_ms, best_beginner_at, best_intermediate_ms, best_intermediate_at
            ) VALUES (
              #{userId}, #{gameCode}, 1, #{win}, #{draw}, #{forfeit}, #{score},
              #{beginnerMs,jdbcType=INTEGER}, #{beginnerAt,jdbcType=TIMESTAMP},
              #{intermediateMs,jdbcType=INTEGER}, #{intermediateAt,jdbcType=TIMESTAMP}
            ) AS incoming
            ON DUPLICATE KEY UPDATE
              valid_matches = user_game_stats.valid_matches + 1,
              win_matches = user_game_stats.win_matches + incoming.win_matches,
              draw_matches = user_game_stats.draw_matches + incoming.draw_matches,
              forfeit_matches = user_game_stats.forfeit_matches + incoming.forfeit_matches,
              total_score = user_game_stats.total_score + incoming.total_score,
              best_beginner_at = IF(incoming.best_beginner_ms IS NOT NULL AND
                (user_game_stats.best_beginner_ms IS NULL OR incoming.best_beginner_ms < user_game_stats.best_beginner_ms),
                incoming.best_beginner_at, user_game_stats.best_beginner_at),
              best_beginner_ms = IF(incoming.best_beginner_ms IS NOT NULL AND
                (user_game_stats.best_beginner_ms IS NULL OR incoming.best_beginner_ms < user_game_stats.best_beginner_ms),
                incoming.best_beginner_ms, user_game_stats.best_beginner_ms),
              best_intermediate_at = IF(incoming.best_intermediate_ms IS NOT NULL AND
                (user_game_stats.best_intermediate_ms IS NULL OR
                 incoming.best_intermediate_ms < user_game_stats.best_intermediate_ms),
                incoming.best_intermediate_at, user_game_stats.best_intermediate_at),
              best_intermediate_ms = IF(incoming.best_intermediate_ms IS NOT NULL AND
                (user_game_stats.best_intermediate_ms IS NULL OR
                 incoming.best_intermediate_ms < user_game_stats.best_intermediate_ms),
                incoming.best_intermediate_ms, user_game_stats.best_intermediate_ms)
            """)
    void accumulate(Delta delta);

    String COUNTS = """
            SELECT game_code, valid_matches, win_matches, draw_matches, forfeit_matches, total_score,
                   best_beginner_ms, best_intermediate_ms
            FROM user_game_stats
            WHERE user_id = #{userId}
            """;

    @Select(COUNTS)
    List<Counters> cards(long userId);

    @Select(COUNTS + " AND game_code = #{gameCode}")
    Counters card(@Param("userId") long userId, @Param("gameCode") GameCode gameCode);

    @Select("""
            <script>
            SELECT user_id, SUM(valid_matches) AS total_matches
            FROM user_game_stats WHERE user_id IN
              <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            GROUP BY user_id
            </script>
            """)
    List<UserTotal> totals(@Param("ids") List<Long> userIds);

    record Delta(
            long userId,
            GameCode gameCode,
            int win,
            int draw,
            int forfeit,
            int score,
            Integer beginnerMs,
            LocalDateTime beginnerAt,
            Integer intermediateMs,
            LocalDateTime intermediateAt
    ) {
    }

    record Counters(
            GameCode gameCode,
            int validMatches,
            int winMatches,
            int drawMatches,
            int forfeitMatches,
            long totalScore,
            Integer bestBeginnerMs,
            Integer bestIntermediateMs
    ) {
        @JsonProperty
        public double winRate() {
            return validMatches == 0 ? 0 : 100.0 * winMatches / validMatches;
        }

        public static Counters empty(GameCode gameCode) {
            return new Counters(
                    gameCode,
                    0,
                    0,
                    0,
                    0,
                    0,
                    null,
                    null
            );
        }
    }

    record UserTotal(long userId, long totalMatches) {
    }
}

package com.juwan.platform.social.stats.mapper;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.MatchSettledEvent.EndType;
import com.juwan.platform.foundation.room.MatchSettledEvent.Outcome;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/** 结算主单与冻结席位明细的批量落盘和个人历史查询。 */
@Mapper
public interface MatchHistoryMapper {

    @Insert("""
            INSERT INTO match_record (
              match_no, room_code, game_code, start_time, end_time,
              duration_ms, valid_player_count, end_type, summary_json
            ) VALUES (
              #{matchNo}, #{roomCode}, #{gameCode}, #{startTime}, #{endTime},
              #{durationMs}, #{playerCount}, #{endType}, #{summaryJson}
            )
            """)
    void insertMatch(MatchRow row);

    @Select("SELECT EXISTS(SELECT 1 FROM match_record WHERE match_no = #{matchNo})")
    boolean hasMatch(String matchNo);

    @Insert("""
            <script>
            INSERT INTO match_participant (
              match_no, seat_no, actor_type, user_id, display_nickname, in_game_role, rank_no,
              outcome, score_value, duration_score_ms, mine_hits, actual_finish_ms, pace_samples_json, is_forfeit
            ) VALUES
            <foreach collection="players" item="player" separator=",">
              (#{player.matchNo}, #{player.seatNo}, #{player.actorType},
               #{player.userId,jdbcType=BIGINT}, #{player.displayNickname}, #{player.inGameRole},
               #{player.rankNo}, #{player.outcome}, #{player.scoreValue},
               #{player.durationScoreMs,jdbcType=INTEGER}, #{player.mineHits,jdbcType=INTEGER},
               #{player.actualFinishMs,jdbcType=INTEGER}, #{player.paceSamplesJson,jdbcType=VARCHAR},
               #{player.forfeit})
            </foreach>
            </script>
            """)
    void insertParticipants(@Param("players") List<ParticipantRow> players);

    @Select("""
            SELECT m.match_no, m.game_code, g.game_name, m.room_code, m.end_time, m.end_type,
                   p.outcome, p.rank_no, p.score_value, p.duration_score_ms, p.actual_finish_ms, p.mine_hits,
                   JSON_UNQUOTE(JSON_EXTRACT(m.summary_json, '$.difficulty')) AS difficulty
            FROM match_participant p
            JOIN match_record m ON m.match_no = p.match_no
            JOIN game_catalog g ON g.game_code = m.game_code
            WHERE p.user_id = #{userId}
            ORDER BY m.end_time DESC, m.id DESC
            LIMIT 50
            """)
    List<RecentRow> recent(long userId);

    @Select("""
            <script>
            SELECT match_no, display_nickname, actor_type, in_game_role, outcome, rank_no,
                   score_value, duration_score_ms, mine_hits, actual_finish_ms, is_forfeit
            FROM match_participant
            WHERE match_no IN
              <foreach collection="matches" item="match" open="(" separator="," close=")">
                #{match}
              </foreach>
            ORDER BY rank_no, seat_no
            </script>
            """)
    List<HistoryPlayerRow> participants(@Param("matches") List<String> matchNumbers);

    record MatchRow(
            String matchNo,
            String roomCode,
            GameCode gameCode,
            LocalDateTime startTime,
            LocalDateTime endTime,
            int durationMs,
            int playerCount,
            EndType endType,
            String summaryJson
    ) {
    }

    record ParticipantRow(
            String matchNo,
            int seatNo,
            String actorType,
            Long userId,
            String displayNickname,
            String inGameRole,
            int rankNo,
            Outcome outcome,
            int scoreValue,
            Integer durationScoreMs,
            Integer mineHits,
            Integer actualFinishMs,
            String paceSamplesJson,
            boolean forfeit
    ) {
    }

    record RecentRow(
            String matchNo,
            GameCode gameCode,
            String gameName,
            String roomCode,
            LocalDateTime endTime,
            EndType endType,
            Outcome myOutcome,
            int myRank,
            int myScoreValue,
            Integer myDurationScoreMs,
            Integer myActualFinishMs,
            Integer myMineHits,
            String difficulty
    ) {
    }

    record HistoryPlayerRow(
            @JsonIgnore String matchNo,
            String displayNickname,
            String actorType,
            String inGameRole,
            Outcome outcome,
            int rankNo,
            int scoreValue,
            Integer durationScoreMs,
            Integer mineHits,
            Integer actualFinishMs,
            boolean forfeit
    ) {
    }
}

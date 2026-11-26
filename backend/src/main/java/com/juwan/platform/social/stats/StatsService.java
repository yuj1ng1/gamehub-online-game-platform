package com.juwan.platform.social.stats;

import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.MatchSettledEvent.EndType;
import com.juwan.platform.foundation.room.MatchSettledEvent.Outcome;
import com.juwan.platform.social.stats.mapper.GameStatsMapper;
import com.juwan.platform.social.stats.mapper.GameStatsMapper.Counters;
import com.juwan.platform.social.stats.mapper.MatchHistoryMapper;
import com.juwan.platform.social.stats.mapper.MatchHistoryMapper.HistoryPlayerRow;
import com.juwan.platform.social.stats.mapper.MatchHistoryMapper.RecentRow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 个人卡片与流水来自同一数据库视图，所有参与者快照一次批量读取。 */
@Service
@RequiredArgsConstructor
public class StatsService {

    private final GameStatsMapper stats;
    private final MatchHistoryMapper history;

    @Transactional(readOnly = true)
    public PersonalStats personal(long userId) {
        Map<GameCode, Counters> existing = stats.cards(userId).stream()
                .collect(Collectors.toMap(Counters::gameCode, Function.identity()));
        List<Counters> cards = Arrays.stream(GameCode.values())
                .map(game -> existing.getOrDefault(game, Counters.empty(game)))
                .toList();

        List<RecentRow> rows = history.recent(userId);
        if (rows.isEmpty()) {
            return new PersonalStats(cards, List.of());
        }

        List<String> numbers = rows.stream().map(RecentRow::matchNo).toList();
        Map<String, List<HistoryPlayerRow>> players = history.participants(numbers).stream()
                .collect(Collectors.groupingBy(HistoryPlayerRow::matchNo));
        List<RecentMatch> matches = rows.stream().map(row -> new RecentMatch(
                row.matchNo(),
                row.gameCode(),
                row.gameName(),
                row.roomCode(),
                row.endTime(),
                row.endType(),
                row.myOutcome(),
                row.myRank(),
                row.myScoreValue(),
                row.myDurationScoreMs(),
                row.myActualFinishMs(),
                row.myMineHits(),
                row.difficulty(),
                players.getOrDefault(row.matchNo(), List.of())
        )).toList();
        return new PersonalStats(cards, matches);
    }

    public record PersonalStats(List<Counters> cards, List<RecentMatch> recentMatches) {
    }

    /** 避免直接返回主单 JSON，其中可能含不用于分享的终局细节。 */
    public record RecentMatch(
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
            String difficulty,
            List<HistoryPlayerRow> participants
    ) {
    }
}

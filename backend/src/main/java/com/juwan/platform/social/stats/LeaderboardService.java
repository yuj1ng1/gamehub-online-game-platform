package com.juwan.platform.social.stats;

import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.social.stats.mapper.GameStatsMapper;
import com.juwan.platform.social.stats.mapper.GameStatsMapper.Counters;
import com.juwan.platform.social.stats.mapper.LeaderboardMapper;
import com.juwan.platform.social.stats.mapper.LeaderboardMapper.RankRow;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/** 缓存五张公开榜的前 50 名，个人排名可查询榜单范围之外的合格用户。 */
@Service
public class LeaderboardService {

    private static final long TTL_MS = Duration.ofMinutes(5).toMillis();
    private static final int TOP_SIZE = 50;

    private final Clock clock;
    private final LeaderboardMapper rankings;
    private final GameStatsMapper stats;
    private final Map<BoardType, Cache> caches = new EnumMap<>(BoardType.class);

    public LeaderboardService(
            Clock clock,
            LeaderboardMapper rankings,
            GameStatsMapper stats
    ) {
        this.clock = clock;
        this.rankings = rankings;
        this.stats = stats;
        for (BoardType board : BoardType.values()) {
            caches.put(board, new Cache());
        }
    }

    public Map<String, Object> board(BoardType board, ActorPrincipal actor) {
        List<RankRow> entries = top(board);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("boardType", board);
        response.put("entries", entries);
        if (actor.role() == Role.USER) {
            putPersonal(
                    response,
                    board,
                    actor.userId(),
                    entries
            );
        }
        return response;
    }

    public void invalidate(GameCode gameCode) {
        caches.forEach((board, cache) -> {
            if (board.gameCode() == gameCode) {
                cache.invalidate();
            }
        });
    }

    public void invalidateAll() {
        caches.values().forEach(Cache::invalidate);
    }

    private void putPersonal(
            Map<String, Object> response,
            BoardType board,
            long userId,
            List<RankRow> entries
    ) {
        RankRow me = entries.stream()
                .filter(entry -> entry.userId() == userId)
                .findFirst()
                .orElse(null);
        if (me == null && entries.size() == TOP_SIZE) {
            me = rankings.personal(board, userId);
        }
        if (me != null) {
            response.put("myRank", me.rank());
            response.put("myMetric", me.metric());
            response.put("remaining", 0);
            return;
        }

        Counters personal = stats.card(userId, board.gameCode());
        Counters counters = personal == null ? Counters.empty(board.gameCode()) : personal;
        Number metric = switch (board) {
            case GOMOKU -> counters.winRate();
            case DRAW_GUESS -> counters.totalScore();
            case UNDERCOVER -> counters.winMatches();
            case MINESWEEPER_BEGINNER -> counters.bestBeginnerMs();
            case MINESWEEPER_INTERMEDIATE -> counters.bestIntermediateMs();
        };
        long remaining = switch (board) {
            case GOMOKU -> 10 - counters.validMatches();
            case DRAW_GUESS -> 1 - counters.totalScore();
            case UNDERCOVER -> 3 - counters.winMatches();
            case MINESWEEPER_BEGINNER, MINESWEEPER_INTERMEDIATE -> metric == null ? 1 : 0;
        };
        // 可能刚提交一局，前 50 的读取与个人查询跨过提交边界。
        if (remaining <= 0) {
            me = rankings.personal(board, userId);
        }

        response.put("myRank", me == null ? null : me.rank());
        response.put("myMetric", me == null ? metric : Double.valueOf(me.metric()));
        response.put("remaining", Math.max(0, remaining));
    }

    private List<RankRow> top(BoardType board) {
        Cache cache = caches.get(board);
        Snapshot current = cache.snapshot;
        if (current != null && current.expiresAt() > clock.millis()) {
            return current.entries();
        }

        cache.loadLock.lock();
        try {
            while (true) {
                long version;
                synchronized (cache) {
                    current = cache.snapshot;
                    if (current != null && current.expiresAt() > clock.millis()) {
                        return current.entries();
                    }
                    version = cache.version;
                }

                List<RankRow> entries = List.copyOf(rankings.top(board));
                synchronized (cache) {
                    // 查询期间有结算提交时丢弃旧视图，提交回调无需等待数据库查询。
                    if (version == cache.version) {
                        cache.snapshot = new Snapshot(entries, clock.millis() + TTL_MS);
                        return entries;
                    }
                }
            }
        } finally {
            cache.loadLock.unlock();
        }
    }

    private static final class Cache {
        private final ReentrantLock loadLock = new ReentrantLock();
        private volatile Snapshot snapshot;
        private long version;

        private synchronized void invalidate() {
            version++;
            snapshot = null;
        }
    }

    private record Snapshot(List<RankRow> entries, long expiresAt) {
    }
}

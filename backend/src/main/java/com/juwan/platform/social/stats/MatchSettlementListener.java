package com.juwan.platform.social.stats;

import com.fasterxml.jackson.databind.JsonNode;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.MatchSettledEvent;
import com.juwan.platform.foundation.room.MatchSettledEvent.EndType;
import com.juwan.platform.foundation.room.MatchSettledEvent.Outcome;
import com.juwan.platform.foundation.room.MatchSettledEvent.PlayerResult;
import com.juwan.platform.foundation.room.MatchStartContext.Participant;
import com.juwan.platform.social.stats.mapper.GameStatsMapper;
import com.juwan.platform.social.stats.mapper.GameStatsMapper.Delta;
import com.juwan.platform.social.stats.mapper.MatchHistoryMapper;
import com.juwan.platform.social.stats.mapper.MatchHistoryMapper.MatchRow;
import com.juwan.platform.social.stats.mapper.MatchHistoryMapper.ParticipantRow;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 只消费房间底座发布的终局，强拆路径不会经过此入口。每次重试使用独立事务。 */
@Slf4j
@Component
public class MatchSettlementListener {

    private final MatchHistoryMapper history;
    private final GameStatsMapper stats;
    private final LeaderboardService boards;
    private final TransactionTemplate transaction;
    private final Executor workers;
    private final ScheduledExecutorService retries;
    private final long[] backoffMs;

    public MatchSettlementListener(
            MatchHistoryMapper history,
            GameStatsMapper stats,
            LeaderboardService boards,
            PlatformTransactionManager transactionManager,
            @Qualifier("settlementExecutor") Executor workers,
            @Qualifier("settlementRetryScheduler") ScheduledExecutorService retries,
            @Value("${app.settlement.retry-delays-ms:1000,3000,10000}") long[] backoffMs
    ) {
        if (backoffMs.length != 3 || java.util.Arrays.stream(backoffMs).anyMatch(delay -> delay < 0)) {
            throw new IllegalArgumentException("结算重试需要三项非负延迟");
        }

        this.history = history;
        this.stats = stats;
        this.boards = boards;
        transaction = new TransactionTemplate(transactionManager);
        this.workers = workers;
        this.retries = retries;
        this.backoffMs = backoffMs.clone();
    }

    @Async("settlementExecutor")
    @EventListener
    public void onMatchSettled(MatchSettledEvent event) {
        if (event.result().endType() == EndType.INVALID) {
            return;
        }
        attempt(event, 0);
    }

    private void attempt(MatchSettledEvent event, int retryNo) {
        try {
            persist(event);
        } catch (RuntimeException exception) {
            if (retryNo == backoffMs.length) {
                logFailure(event, retryNo, exception);
                return;
            }
            try {
                retries.schedule(
                        () -> submitRetry(event, retryNo + 1),
                        backoffMs[retryNo],
                        TimeUnit.MILLISECONDS
                );
            } catch (RejectedExecutionException rejected) {
                logFailure(
                        event,
                        retryNo,
                        rejected
                );
            }
        }
    }

    private void submitRetry(MatchSettledEvent event, int retryNo) {
        try {
            workers.execute(() -> attempt(event, retryNo));
        } catch (RejectedExecutionException exception) {
            logFailure(
                    event,
                    retryNo,
                    exception
            );
        }
    }

    private void logFailure(
            MatchSettledEvent event,
            int retryNo,
            RuntimeException exception
    ) {
        // SQL 异常可能携带昵称、词对和其他局内数据，仅记录定位字段。
        log.atError()
                .setMessage("对局结算写入失败")
                .addKeyValue("matchNo", event.matchNo())
                .addKeyValue("gameCode", event.gameCode())
                .addKeyValue("retryNo", retryNo)
                .addKeyValue("failureType", exception.getClass().getSimpleName())
                .log();
    }

    private void persist(MatchSettledEvent event) {
        Map<Integer, PlayerResult> results = event.result().results().stream()
                .collect(Collectors.toMap(PlayerResult::seatNo, Function.identity()));
        List<Participant> participants = event.start().participants();
        List<Participant> accounts = participants.stream()
                .filter(player -> player.platformRole() == Role.USER && results.containsKey(player.seatNo()))
                .sorted(Comparator.comparingLong(Participant::userId))
                .toList();
        if (accounts.isEmpty()) {
            return;
        }
        if (participants.size() != results.size()
                || participants.stream().anyMatch(player -> !results.containsKey(player.seatNo()))) {
            throw new IllegalArgumentException("终局结果与开局席位不一致");
        }

        LocalDateTime start = ClockUtil.toBusinessTime(Instant.ofEpochMilli(event.start().startedAtTs()));
        LocalDateTime end = ClockUtil.toBusinessTime(Instant.ofEpochMilli(event.endedAtTs()));
        JsonNode summary = event.result().summary();
        MatchRow match = new MatchRow(
                event.matchNo(),
                event.roomCode(),
                event.gameCode(),
                start,
                end,
                Math.toIntExact(Math.max(0, event.endedAtTs() - event.start().startedAtTs())),
                participants.size(),
                event.result().endType(),
                summary == null ? "{}" : summary.toString()
        );
        List<ParticipantRow> rows = participants.stream()
                .map(player -> historyRow(event.matchNo(), player, results.get(player.seatNo())))
                .toList();

        Boolean inserted = transaction.execute(status -> {
            try {
                history.insertMatch(match);
            } catch (DuplicateKeyException duplicate) {
                // 只在主单 INSERT 处识别幂等冲突，明细冲突仍旧回滚并重试。
                status.setRollbackOnly();
                return false;
            }

            history.insertParticipants(rows);
            String difficulty = summary == null ? "" : summary.path("difficulty").asText();
            for (Participant account : accounts) {
                stats.accumulate(delta(match, difficulty, account, results.get(account.seatNo())));
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    boards.invalidate(event.gameCode());
                }
            });
            return true;
        });
        if (Boolean.FALSE.equals(inserted) && !history.hasMatch(event.matchNo())) {
            throw new IllegalStateException("幂等冲突后未找到已提交主单");
        }
    }

    private ParticipantRow historyRow(
            String matchNo,
            Participant player,
            PlayerResult result
    ) {
        boolean guest = player.platformRole() == Role.GUEST;
        JsonNode pace = result.paceSamples();
        return new ParticipantRow(
                matchNo,
                player.seatNo(),
                guest ? "GUEST" : "USER",
                guest ? null : player.userId(),
                player.nickname(),
                Objects.requireNonNullElse(result.inGameRole(), "PLAYER"),
                result.rankNo(),
                result.outcome(),
                result.scoreValue(),
                result.durationScoreMs(),
                result.mineHits(),
                result.actualFinishMs(),
                pace == null ? null : pace.toString(),
                result.forfeit()
        );
    }

    private Delta delta(
            MatchRow match,
            String difficulty,
            Participant account,
            PlayerResult result
    ) {
        Integer beginner = null;
        Integer intermediate = null;
        if (match.gameCode() == GameCode.MINESWEEPER
                && result.outcome() != Outcome.DNF
                && result.actualFinishMs() != null) {
            if ("BEGINNER".equals(difficulty)) {
                beginner = result.durationScoreMs();
            }
            if ("INTERMEDIATE".equals(difficulty)) {
                intermediate = result.durationScoreMs();
            }
        }

        return new Delta(
                account.userId(),
                match.gameCode(),
                result.outcome() == Outcome.WIN ? 1 : 0,
                result.outcome() == Outcome.DRAW ? 1 : 0,
                result.forfeit() ? 1 : 0,
                result.scoreValue(),
                beginner,
                beginner == null ? null : match.endTime(),
                intermediate,
                intermediate == null ? null : match.endTime()
        );
    }
}

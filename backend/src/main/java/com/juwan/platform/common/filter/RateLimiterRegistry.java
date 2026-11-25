package com.juwan.platform.common.filter;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/** 以限流规则和主体组成独立滑动窗口，同键的发放和过期清理原子执行。 */
@Component
@RequiredArgsConstructor
public class RateLimiterRegistry {

    private final Clock clock;
    private final ConcurrentHashMap<Key, Deque<Long>> windows = new ConcurrentHashMap<>();

    /** 消耗一次配额，拒绝的请求不延长已存在的限流窗口。 */
    public void acquire(Rule rule, String subject) {
        windows.compute(new Key(rule, subject), (key, existing) -> {
            long now = clock.millis();
            Deque<Long> timestamps = existing == null ? new ArrayDeque<>() : existing;
            discardExpired(
                    timestamps,
                    now,
                    rule
            );
            if (timestamps.size() >= rule.limit) {
                throw new BizException(ErrorCode.RATE_LIMITED);
            }

            timestamps.addLast(now);
            return timestamps;
        });
    }

    @Scheduled(fixedDelay = 30_000)
    void evictExpiredWindows() {
        long now = clock.millis();
        windows.forEach((key, ignored) -> windows.computeIfPresent(key, (currentKey, timestamps) -> {
            discardExpired(
                    timestamps,
                    now,
                    currentKey.rule()
            );
            return timestamps.isEmpty() ? null : timestamps;
        }));
    }

    private void discardExpired(
            Deque<Long> timestamps,
            long now,
            Rule rule
    ) {
        long cutoff = now - rule.windowMs;
        while (!timestamps.isEmpty() && timestamps.getFirst() <= cutoff) {
            timestamps.removeFirst();
        }
    }

    /** 第 03 册统一限流策略，登录与游客入口共享 ENTER 配额。 */
    public enum Rule {
        REGISTER(5, Duration.ofHours(1)),
        ENTER(10, Duration.ofMinutes(1)),
        CREATE_ROOM(1, Duration.ofSeconds(10)),
        ROOM_PASSWORD(5, Duration.ofMinutes(1)),
        CHAT(1, Duration.ofMillis(1500)),
        INVITE(1, Duration.ofSeconds(15));

        private final int limit;
        private final long windowMs;

        Rule(int limit, Duration window) {
            this.limit = limit;
            this.windowMs = window.toMillis();
        }
    }

    private record Key(Rule rule, String subject) {
    }
}

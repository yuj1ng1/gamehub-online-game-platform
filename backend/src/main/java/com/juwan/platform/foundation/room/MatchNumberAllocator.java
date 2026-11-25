package com.juwan.platform.foundation.room;

import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.CodeGenerator;
import com.juwan.platform.foundation.room.mapper.MatchSequenceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** 同一北京时间日期内沿用房间码的对局序号，房间回收不重置序号。 */
@Component
@RequiredArgsConstructor
public class MatchNumberAllocator {

    private final MatchSequenceMapper mapper;
    private final Clock clock;
    private final ConcurrentHashMap<Scope, AtomicLong> sequences = new ConcurrentHashMap<>();

    public String next(String roomCode, Instant startedAt) {
        LocalDate date = ClockUtil.toBusinessTime(startedAt).toLocalDate();
        AtomicLong sequence = sequences.computeIfAbsent(new Scope(date, roomCode), scope -> {
            String prefix = "M" + scope.date().format(DateTimeFormatter.BASIC_ISO_DATE)
                    + "!_" + scope.roomCode() + "!_%";
            return new AtomicLong(mapper.lastSequence(scope.roomCode(), prefix));
        });
        return CodeGenerator.matchNo(
                roomCode,
                sequence.incrementAndGet(),
                startedAt
        );
    }

    @Scheduled(fixedDelay = 3_600_000)
    void discardOldDays() {
        LocalDate cutoff = ClockUtil.toBusinessTime(clock.instant()).toLocalDate().minusDays(1);
        sequences.keySet().removeIf(scope -> scope.date().isBefore(cutoff));
    }

    private record Scope(LocalDate date, String roomCode) {
    }
}

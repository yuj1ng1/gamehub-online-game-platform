package com.juwan.platform.foundation.room;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 用可推进时钟驱动房间定时器，保留任务键替换、房间锁和过期检查。 */
final class RoomTimerTestSupport {

    private RoomTimerTestSupport() {
    }

    static final class TestClock extends Clock {

        long now = Instant.parse("2026-11-26T08:00:00Z").toEpochMilli();

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant(), zone);
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }
    }

    static final class ManualTimers extends RoomSchedulerRegistry {

        private final TestClock clock;
        private final Map<Key, Task> pending = new LinkedHashMap<>();

        ManualTimers(TestClock clock) {
            super(clock);
            this.clock = clock;
        }

        @Override
        void schedule(
                RoomContext room,
                String key,
                long deadlineTs,
                Runnable callback
        ) {
            room.requireLock();
            pending.put(
                    new Key(room.roomInstanceId(), key),
                    new Task(
                            room,
                            room.matchNo(),
                            room.phaseEpoch(),
                            deadlineTs,
                            callback
                    )
            );
        }

        @Override
        void cancel(RoomContext room, String key) {
            room.requireLock();
            pending.remove(new Key(room.roomInstanceId(), key));
        }

        @Override
        void cancelRoom(RoomContext room) {
            room.requireLock();
            pending.keySet().removeIf(key -> key.roomInstanceId().equals(room.roomInstanceId()));
        }

        void advanceBy(long milliseconds) {
            long until = clock.now + milliseconds;
            while (true) {
                var entry = pending.entrySet().stream()
                        .filter(candidate -> candidate.getValue().deadlineTs() <= until)
                        .min(Comparator.comparingLong(candidate -> candidate.getValue().deadlineTs()))
                        .orElse(null);
                if (entry == null) {
                    clock.now = until;
                    return;
                }
                pending.remove(entry.getKey());
                Task task = entry.getValue();
                clock.now = Math.max(clock.now, task.deadlineTs());
                task.room().lock.lock();
                try {
                    if (task.room().state != RoomState.DESTROYED
                            && Objects.equals(task.matchNo(), task.room().matchNo())
                            && task.phaseEpoch() == task.room().phaseEpoch()) {
                        task.callback().run();
                    }
                } finally {
                    task.room().lock.unlock();
                }
            }
        }

        private record Key(UUID roomInstanceId, String timer) {
        }

        private record Task(
                RoomContext room,
                String matchNo,
                long phaseEpoch,
                long deadlineTs,
                Runnable callback
        ) {
        }
    }
}

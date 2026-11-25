package com.juwan.platform.foundation.room;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 按房间实例与任务键管理延迟回调，登记、替换和执行均在对应房间锁内。 */
@Slf4j
@Component
public class RoomSchedulerRegistry {

    private final Clock clock;
    private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(
            4,
            Thread.ofPlatform().daemon().name("room-timer-", 0).factory()
    );
    private final ConcurrentHashMap<UUID, Map<String, Task>> tasks = new ConcurrentHashMap<>();

    public RoomSchedulerRegistry(Clock clock) {
        this.clock = clock;
        executor.setRemoveOnCancelPolicy(true);
    }

    void schedule(
            RoomContext room,
            String key,
            long deadlineTs,
            Runnable callback
    ) {
        room.requireLock();
        cancel(room, key);
        Task task = new Task(
                room.roomInstanceId(),
                room.matchNo(),
                room.phaseEpoch(),
                deadlineTs
        );
        tasks.computeIfAbsent(room.roomInstanceId(), ignored -> new HashMap<>()).put(key, task);
        task.future = executor.schedule(
                () -> run(
                        room,
                        key,
                        task,
                        callback
                ),
                Math.max(0, deadlineTs - clock.millis()),
                TimeUnit.MILLISECONDS
        );
    }

    void cancel(RoomContext room, String key) {
        room.requireLock();
        Map<String, Task> pending = tasks.get(room.roomInstanceId());
        if (pending == null) {
            return;
        }
        Task removed = pending.remove(key);
        if (removed != null) {
            removed.future.cancel(false);
        }
        if (pending.isEmpty()) {
            tasks.remove(room.roomInstanceId(), pending);
        }
    }

    void cancelRoom(RoomContext room) {
        room.requireLock();
        Map<String, Task> pending = tasks.remove(room.roomInstanceId());
        if (pending != null) {
            pending.values().forEach(task -> task.future.cancel(false));
        }
    }

    private void run(
            RoomContext room,
            String key,
            Task task,
            Runnable callback
    ) {
        room.lock.lock();
        try {
            Map<String, Task> pending = tasks.get(room.roomInstanceId());
            if (pending == null || !pending.remove(key, task)) {
                return;
            }
            if (pending.isEmpty()) {
                tasks.remove(room.roomInstanceId(), pending);
            }

            // 房间码会复用，阶段也可能提前结束。仅当前实例、对局与阶段一致时回调才有权修改状态。
            if (room.state == RoomState.DESTROYED
                    || !task.roomInstanceId.equals(room.roomInstanceId())
                    || !Objects.equals(task.matchNo, room.matchNo())
                    || task.phaseEpoch != room.phaseEpoch()) {
                return;
            }
            if (clock.millis() < task.deadlineTs) {
                // 线程池按相对时间唤醒，系统时钟回拨时继续等待原服务端截止时刻。
                schedule(
                        room,
                        key,
                        task.deadlineTs,
                        callback
                );
                return;
            }
            callback.run();
        } catch (RuntimeException exception) {
            log.error(
                    "房间定时任务失败，房间实例={}，对局={}，异常类型={}",
                    task.roomInstanceId,
                    task.matchNo,
                    exception.getClass().getName()
            );
        } finally {
            room.lock.unlock();
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }

    private static final class Task {

        private final UUID roomInstanceId;
        private final String matchNo;
        private final long phaseEpoch;
        private final long deadlineTs;
        private ScheduledFuture<?> future;

        private Task(
                UUID roomInstanceId,
                String matchNo,
                long phaseEpoch,
                long deadlineTs
        ) {
            this.roomInstanceId = roomInstanceId;
            this.matchNo = matchNo;
            this.phaseEpoch = phaseEpoch;
            this.deadlineTs = deadlineTs;
        }
    }
}

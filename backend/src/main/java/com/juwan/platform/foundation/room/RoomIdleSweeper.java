package com.juwan.platform.foundation.room;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** 每分钟巡检非对局房间，最终销毁判定由房间服务在实例锁内执行。 */
@Component
@RequiredArgsConstructor
public class RoomIdleSweeper {

    private final RoomPool pool;
    private final RoomService rooms;
    private final Clock clock;

    @Scheduled(fixedDelay = 60_000)
    void sweep() {
        long now = clock.millis();
        for (RoomContext room : pool.snapshot()) {
            rooms.closeIdle(room, now);
        }
    }
}

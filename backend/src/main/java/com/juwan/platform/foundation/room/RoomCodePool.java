package com.juwan.platform.foundation.room;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.util.CodeGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Comparator;
import java.util.HashSet;
import java.util.PriorityQueue;
import java.util.Set;

/** 活跃和冷却中的六位房间码统一占用，冷却到期之后才能重新分配。 */
@Component
@RequiredArgsConstructor
public class RoomCodePool {

    static final long COOLDOWN_MS = 30_000;

    private final Clock clock;
    private final Set<String> reserved = new HashSet<>();
    private final PriorityQueue<ReleasedCode> cooling = new PriorityQueue<>(
            Comparator.comparingLong(ReleasedCode::availableAt)
    );

    synchronized String acquire() {
        long now = clock.millis();
        while (!cooling.isEmpty() && cooling.peek().availableAt() <= now) {
            reserved.remove(cooling.remove().roomCode());
        }

        for (int attempt = 0; attempt < 32; attempt++) {
            String candidate = CodeGenerator.roomCode();
            if (reserved.add(candidate)) {
                return candidate;
            }
        }

        for (int code = 100_000; code <= 999_999; code++) {
            String candidate = Integer.toString(code);
            if (reserved.add(candidate)) {
                return candidate;
            }
        }
        throw new BizException(ErrorCode.ROOM_CAPACITY_FULL);
    }

    synchronized void recycle(String code) {
        // 冷却期间，同一号码尚未重新分配，迟到的 HTTP 请求不会落到新房间。
        cooling.add(new ReleasedCode(code, clock.millis() + COOLDOWN_MS));
    }

    private record ReleasedCode(String roomCode, long availableAt) {
    }
}

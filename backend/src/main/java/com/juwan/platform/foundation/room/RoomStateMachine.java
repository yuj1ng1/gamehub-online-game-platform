package com.juwan.platform.foundation.room;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;

/** 在房间锁内维护可开局条件和五态转换。 */
public final class RoomStateMachine {

    private RoomStateMachine() {
    }

    static void recalculateReady(RoomContext room) {
        room.requireLock();
        if (!room.state.isWaiting()) {
            return;
        }

        boolean ready = room.hostActorId != null && room.seats.size() >= room.minPlayers
                && room.seats.values().stream().allMatch(seat -> seat.online()
                && (seat.ready || seat.principal().actorId().equals(room.hostActorId)));
        room.state = ready ? RoomState.READY : RoomState.WAITING;
    }

    static void requireWaiting(RoomContext room) {
        if (!room.state.isWaiting()) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID);
        }
    }

    static void transition(RoomContext room, RoomState target) {
        room.requireLock();
        boolean allowed = switch (room.state) {
            case WAITING -> target == RoomState.DESTROYED;
            case READY -> target == RoomState.PLAYING || target == RoomState.DESTROYED;
            case PLAYING -> target == RoomState.SETTLING || target == RoomState.DESTROYED;
            case SETTLING -> target == RoomState.WAITING || target == RoomState.DESTROYED;
            case DESTROYED -> false;
        };
        if (!allowed) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID);
        }

        room.state = target;
        room.advancePhase();
    }
}

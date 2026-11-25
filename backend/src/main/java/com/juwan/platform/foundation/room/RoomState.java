package com.juwan.platform.foundation.room;

/** 房间对外可观察的五态。 */
public enum RoomState {
    WAITING,
    READY,
    PLAYING,
    SETTLING,
    DESTROYED;

    public boolean isWaiting() {
        return this == WAITING || this == READY;
    }
}

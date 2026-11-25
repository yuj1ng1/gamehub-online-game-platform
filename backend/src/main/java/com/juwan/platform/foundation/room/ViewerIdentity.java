package com.juwan.platform.foundation.room;

/** 指定游戏快照的唯一接收者，观战者 seatNo 固定为 -1。 */
public record ViewerIdentity(
        String viewerActorId,
        Role viewerRole,
        int seatNo
) {

    /** 游戏引擎按此角色与座位决定可以公开的数据。 */
    public enum Role {
        SEATED_PLAYER,
        SPECTATOR
    }
}

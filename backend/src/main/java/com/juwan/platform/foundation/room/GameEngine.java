package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Optional;

/**
 * 房间底座和玩法之间的标准接口。所有回调均在 room.lock 持有时执行。
 * 实现只读已校验的房间信息及操作本局状态，通过结果返回消息和调度需求。
 */
public interface GameEngine {

    GameCode gameCode();

    /** 在分配对局号前检查本玩法的开局资源。 */
    default void verifyStart(RoomContext room) {
    }

    GameInitResult initMatch(RoomContext room, MatchStartContext startCtx);

    EngineDispatchResult handleCommand(
            RoomContext room,
            String actorId,
            String cmdType,
            JsonNode payload,
            long nowMs
    );

    Object buildSnapshotForViewer(
            RoomContext room,
            ViewerIdentity viewer,
            long nowMs
    );

    EngineDispatchResult onPlayerForfeit(
            RoomContext room,
            String actorId,
            ForfeitReason reason,
            long nowMs
    );

    /** 席位在线标记更新后通知引擎，房间仍持锁。 */
    default EngineDispatchResult onPlayerPresenceChanged(
            RoomContext room,
            String actorId,
            boolean online,
            long nowMs
    ) {
        return EngineDispatchResult.empty();
    }

    /** 返回空值时，底座继续执行通用禁言检查和公屏广播。 */
    default Optional<EngineDispatchResult> handleChat(
            RoomContext room,
            String actorId,
            String content,
            long nowMs
    ) {
        return Optional.empty();
    }

    /** 延迟任务只从底座进入，默认沿用 handleCommand 并以空 actorId 标记系统指令。 */
    default EngineDispatchResult handleScheduledCommand(
            RoomContext room,
            String cmdType,
            JsonNode payload,
            long nowMs
    ) {
        return handleCommand(
                room,
                null,
                cmdType,
                payload,
                nowMs
        );
    }
}

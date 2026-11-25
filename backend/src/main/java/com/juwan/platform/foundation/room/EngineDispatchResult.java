package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Set;

/** 引擎提交的出站事件、定时器变更和结算，由底座在房间锁内统一应用。 */
public record EngineDispatchResult(
        List<OutboundPacket> outboundPackets,
        List<ScheduledTask> scheduledTasks,
        Set<String> cancelTaskKeys,
        MatchSettledEvent.Settlement settlementPayload
) {

    public EngineDispatchResult {
        outboundPackets = List.copyOf(outboundPackets);
        scheduledTasks = List.copyOf(scheduledTasks);
        cancelTaskKeys = Set.copyOf(cancelTaskKeys);
    }

    public static EngineDispatchResult empty() {
        return new EngineDispatchResult(
                List.of(),
                List.of(),
                Set.of(),
                null
        );
    }

    /** 批量投递时仅能携带该范围所有接收者均可读取的公开信息。 */
    public enum TargetScope {
        ALL_IN_ROOM,
        SEATED_ONLY,
        SPECTATORS_AND_ELIMINATED,
        DIRECT_ACTORS
    }

    /** 私有数据只能以 DIRECT_ACTORS 发送给明确列举的接收者。 */
    public record OutboundPacket(
            TargetScope scope,
            Set<String> targetActorIds,
            String msgType,
            Object payload
    ) {

        public OutboundPacket {
            targetActorIds = Set.copyOf(targetActorIds);
        }

        public static OutboundPacket gameEvent(Object payload) {
            return new OutboundPacket(
                    TargetScope.ALL_IN_ROOM,
                    Set.of(),
                    "GAME_EVENT",
                    payload
            );
        }

        public static OutboundPacket privateGameEvent(String actorId, Object payload) {
            return new OutboundPacket(
                    TargetScope.DIRECT_ACTORS,
                    Set.of(actorId),
                    "GAME_EVENT",
                    payload
            );
        }
    }

    /** 房间定时回调以服务端内部命令进入引擎，客户端不能使用该入口。 */
    public record ScheduledTask(
            String key,
            long deadlineTs,
            String internalCommand,
            JsonNode payload
    ) {
    }
}

package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.RoomContext.ChatRecord;
import com.juwan.platform.foundation.room.RoomContext.Member;
import com.juwan.platform.foundation.ws.WsEnvelope;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** 在房间锁内构造稳定的公开视图并为同一事件分配相同序号。 */
@Component
@RequiredArgsConstructor
public class RoomNotifications {

    private final Clock clock;
    private final WsOutboundRouter outbound;

    void stateChanged(
            RoomContext room,
            String reason,
            Reply reply
    ) {
        broadcast(
                room,
                "ROOM_STATE_CHANGED",
                snapshot(room, reason),
                reply
        );
    }

    Snapshot snapshot(RoomContext room, String reason) {
        return buildSnapshot(
                room,
                reason,
                null
        );
    }

    Snapshot snapshotForMember(RoomContext room, Member member) {
        return buildSnapshot(
                room,
                null,
                member.recentChatSnapshot()
        );
    }

    private Snapshot buildSnapshot(
            RoomContext room,
            String reason,
            List<ChatRecord> recentMessages
    ) {
        room.requireLock();
        List<SeatView> seats = room.seats.values().stream()
                .sorted(Comparator.comparingInt(member -> member.seatNo))
                .map(this::seatView)
                .toList();
        List<SpectatorView> spectators = room.spectators.values().stream()
                .map(member -> new SpectatorView(
                        member.principal().actorId(),
                        member.principal().nickname(),
                        member.principal().avatarCode()
                ))
                .toList();
        return new Snapshot(
                room.roomCode,
                room.roomInstanceId,
                room.gameCode,
                room.roomName,
                room.state,
                room.hostActorId,
                room.isPrivate(),
                room.allowSpectate,
                room.maxPlayers,
                room.ruleConfig,
                seats,
                spectators,
                room.matchNo(),
                reason,
                recentMessages
        );
    }

    void broadcast(
            RoomContext room,
            String type,
            Object data,
            Reply reply
    ) {
        publish(
                room,
                type,
                data,
                reply,
                member -> true
        );
    }

    void publish(
            RoomContext room,
            String type,
            Object data,
            Reply reply,
            Predicate<Member> receiver
    ) {
        room.requireLock();
        long seq = room.seq.incrementAndGet();
        ChatRecord chatRecord = "CHAT_MESSAGE".equals(type) && data instanceof ChatRecord record
                ? record
                : null;
        Stream.concat(room.seats.values().stream(), room.spectators.values().stream())
                .filter(receiver)
                .forEach(member -> {
                    if (chatRecord != null) {
                        // 仅按实际投递范围记录成员聊天缓冲，严守旁观隔离边界并覆盖短暂离线刷新窗口。
                        member.recordChat(chatRecord);
                    }
                    send(
                            room,
                            member,
                            type,
                            data,
                            reply != null && reply.actorId().equals(member.principal().actorId()) ? reply.reqId() : null,
                            seq
                    );
                });
    }

    void direct(
            RoomContext room,
            Member member,
            String type,
            Object data,
            String reqId
    ) {
        room.requireLock();
        send(
                room,
                member,
                type,
                data,
                reqId,
                room.seq.incrementAndGet()
        );
    }

    private void send(
            RoomContext room,
            Member member,
            String type,
            Object data,
            String reqId,
            long seq
    ) {
        if (!member.online()) {
            return;
        }
        outbound.send(member.session.connection(), WsEnvelope.event(
                type,
                reqId,
                room.roomCode,
                seq,
                clock.millis(),
                data
        ));
    }

    private SeatView seatView(Member member) {
        ActorPrincipal principal = member.principal();
        return new SeatView(
                member.seatNo,
                principal.actorId(),
                principal.nickname(),
                principal.avatarCode(),
                member.ready,
                member.online() ? "ONLINE" : "OFFLINE_GRACE",
                member.grace == null ? null : member.grace.deadlineTs(),
                member.eliminated
        );
    }

    record Reply(String actorId, String reqId) {
    }

    record Snapshot(
            String roomCode,
            UUID roomInstanceId,
            GameCode gameCode,
            String roomName,
            RoomState state,
            String hostActorId,
            boolean isPrivate,
            boolean allowSpectate,
            int maxPlayers,
            Map<String, Object> ruleConfig,
            List<SeatView> seats,
            List<SpectatorView> spectators,
            String matchNo,
            String reason,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<ChatRecord> recentMessages
    ) {
    }

    record SeatView(
            int seatNo,
            String actorId,
            String nickname,
            String avatarCode,
            boolean ready,
            String connectionStatus,
            Long graceDeadlineTs,
            boolean eliminated
    ) {
    }

    record SpectatorView(
            String actorId,
            String nickname,
            String avatarCode
    ) {
    }
}

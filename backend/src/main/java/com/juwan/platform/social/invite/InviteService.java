package com.juwan.platform.social.invite;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.RateLimiterRegistry.Rule;
import com.juwan.platform.common.util.CodeGenerator;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.RoomDestroyedEvent;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.room.RoomService.InviteRoom;
import com.juwan.platform.foundation.session.SessionEntry;
import com.juwan.platform.foundation.session.SessionRegistry;
import com.juwan.platform.foundation.ws.WsEnvelope;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import com.juwan.platform.foundation.ws.WsOutboundRouter.Connection;
import com.juwan.platform.social.friend.FriendService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

/** 保存短期邀约。签发、消费与销毁在同一房间实例锁内串行。 */
@Service
@RequiredArgsConstructor
public class InviteService {

    private static final long INVITE_LIFETIME_MS = 30_000;

    private final SessionRegistry sessions;
    private final RoomService rooms;
    private final FriendService friends;
    private final RateLimiterRegistry limiter;
    private final WsOutboundRouter outbound;
    private final Clock clock;
    private final ConcurrentHashMap<String, Invite> tokens = new ConcurrentHashMap<>();

    public void send(ActorPrincipal principal, long targetId) {
        sessions.withActive(principal, sender -> friends.withAccepted(principal.userId(), targetId, () -> {
            rooms.offerInvite(sender, room -> create(sender, targetId, room));
            return null;
        }));
    }

    public RoomService.Admission accept(ActorPrincipal principal, String token) {
        return sessions.withRoomAdmission(principal, target -> {
            Invite invite = tokens.get(token);
            validate(token, invite, principal.userId());
            return friends.withAccepted(invite.senderId(), invite.targetId(), () -> rooms.acceptInvite(
                    target,
                    invite.room(),
                    invite.senderId(),
                    () -> validate(token, invite, principal.userId()),
                    () -> tokens.remove(token, invite)
            ));
        });
    }

    @EventListener
    void onRoomDestroyed(RoomDestroyedEvent event) {
        tokens.values().removeIf(invite -> invite.room().roomInstanceId().equals(event.roomInstanceId()));
    }

    @Scheduled(fixedDelay = 5_000)
    void removeExpired() {
        long now = clock.millis();
        tokens.values().removeIf(invite -> invite.expiresAt() <= now);
    }

    private void create(
            SessionEntry sender,
            long targetId,
            InviteRoom room
    ) {
        SessionEntry target = sessions.accountSession(targetId);
        Connection connection = target == null ? null : target.onlineConnection();
        if (connection == null || target.room() != null || target.principal().role() != Role.USER) {
            throw new BizException(ErrorCode.INVITE_INVALID_OR_EXPIRED, "好友当前不在大厅空闲");
        }

        ActorPrincipal from = sender.principal();
        long senderId = from.userId();
        limiter.acquire(Rule.INVITE, senderId + ":" + targetId);
        long now = clock.millis();
        long expiresAt = now + INVITE_LIFETIME_MS;
        Invite invite = new Invite(
                senderId,
                targetId,
                room,
                expiresAt
        );
        String token;
        do {
            token = CodeGenerator.tokenId();
        } while (tokens.putIfAbsent(token, invite) != null);
        InviteNotice notice = new InviteNotice(
                token,
                room.roomCode(),
                room.gameCode(),
                room.gameName(),
                from.nickname(),
                from.avatarCode(),
                expiresAt
        );
        outbound.send(connection, WsEnvelope.event(
                "SOCIAL_ROOM_INVITE",
                null,
                null,
                null,
                now,
                notice
        ));
    }

    private void validate(
            String token,
            Invite invite,
            long targetId
    ) {
        if (invite == null
                || invite.targetId() != targetId
                || invite.expiresAt() <= clock.millis()
                || tokens.get(token) != invite) {
            throw new BizException(ErrorCode.INVITE_INVALID_OR_EXPIRED);
        }
    }

    private record Invite(
            long senderId,
            long targetId,
            InviteRoom room,
            long expiresAt
    ) {
    }

    /** 仅向被邀请账号发送的房间外 WS 载荷。 */
    public record InviteNotice(
            String inviteToken,
            String roomCode,
            GameCode gameCode,
            String gameName,
            String fromNickname,
            String fromAvatarCode,
            long expiresAt
    ) {
    }
}

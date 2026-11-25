package com.juwan.platform.foundation.session;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.auth.AuthService.Ban;
import com.juwan.platform.foundation.room.ForfeitReason;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.session.SessionEntry.ConnectionStatus;
import com.juwan.platform.foundation.ws.WsEnvelope;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import com.juwan.platform.foundation.ws.WsOutboundRouter.Connection;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;

import java.time.Clock;
import java.util.Map;
import java.util.function.Consumer;

/** 串行处理同身份登录、连接绑定、掉线与登出，涉及房间时先持身份锁。 */
@Service
@RequiredArgsConstructor
public class SessionService {

    static final long FIRST_CONNECTION_MS = 30_000;
    private static final long INACTIVITY_MS = 30_000;
    private static final long LOBBY_GRACE_MS = 15_000;
    private static final CloseStatus HEARTBEAT_TIMEOUT = new CloseStatus(1001, "HEARTBEAT_TIMEOUT");

    private final SessionRegistry sessions;
    private final RoomService rooms;
    private final WsOutboundRouter outbound;
    private final Clock clock;

    public boolean openGuest(ActorPrincipal principal) {
        return sessions.admit(principal, true) != null;
    }

    public AccountBinding openAccount(ActorPrincipal principal) {
        while (true) {
            SessionEntry entry = sessions.admit(principal, false);
            entry.lock.lock();
            try {
                if (!sessions.isRegistered(entry)) {
                    continue;
                }
                sessions.reserveSlot(entry);
                if (!entry.activeTokenId().equals(principal.tokenId())) {
                    // 换接保留身份锁内最新的公开资料，避免登录查询覆盖并发的资料修改。
                    ActorPrincipal active = entry.principal();
                    replaceAccount(entry, principal.withProfile(active.nickname(), active.avatarCode()));
                }
                RoomService.Current current = rooms.current(entry);
                return new AccountBinding(entry.principal(), current == null ? null : current.roomCode());
            } finally {
                entry.lock.unlock();
            }
        }
    }

    public void connect(ActorPrincipal offered, Connection socket) {
        sessions.withActive(offered, entry -> {
            sessions.reserveSlot(entry);
            Connection previous = entry.connection();
            long now = clock.millis();
            entry.setConnection(socket);
            entry.status = ConnectionStatus.ONLINE;
            entry.lastActiveTs = now;
            entry.releaseAfterTs = 0;
            if (previous != null) {
                kick(previous, "账号已在其他连接打开");
            }
            rooms.reconnected(entry, now);
            return null;
        });
    }

    /** 只有当前连接的合法帧才刷新心跳和执行指令，旧端即使尚未收关帧也无法操作。 */
    public void onMessage(
            ActorPrincipal offered,
            Connection socket,
            Consumer<SessionEntry> command
    ) {
        sessions.withActive(offered, entry -> {
            if (!isCurrentConnection(
                    entry,
                    offered.tokenId(),
                    socket
            )) {
                throw new BizException(ErrorCode.SESSION_KICKED);
            }
            entry.lastActiveTs = clock.millis();
            command.accept(entry);
            return null;
        });
    }

    public void closed(ActorPrincipal offered, Connection socket) {
        sessions.ifCurrent(offered.actorId(), entry -> {
            // 换接先写新凭证并解绑旧 socket。凭证、连接 ID 和在线状态都吻合才进入宽限。
            if (isCurrentConnection(
                    entry,
                    offered.tokenId(),
                    socket
            )) {
                markOffline(entry, clock.millis());
            }
        });
    }

    public void logout(ActorPrincipal principal) {
        sessions.withActive(principal, entry -> {
            revoke(
                    entry,
                    ForfeitReason.ACTIVE_LEAVE,
                    CloseStatus.NORMAL
            );
            return null;
        });
    }

    /** 在身份锁中撤销已确认被封禁的当前凭证，并按封禁原因移出原房间。 */
    public void revokeBanned(SessionEntry entry, Ban ban) {
        Connection socket = entry.connection();
        if (socket != null) {
            outbound.send(socket, WsEnvelope.event(
                    "SYS_ACCOUNT_BANNED",
                    null,
                    null,
                    null,
                    clock.millis(),
                    ban
            ));
        }
        revoke(
                entry,
                ForfeitReason.ACCOUNT_BANNED,
                WsOutboundRouter.ACCOUNT_BANNED
        );
    }

    @Scheduled(fixedDelay = 5_000)
    void sweep() {
        for (SessionEntry entry : sessions.entries()) {
            if (!entry.lock.tryLock()) {
                continue;
            }

            try {
                if (sessions.isRegistered(entry)) {
                    sweepEntry(entry, clock.millis());
                }
            } finally {
                entry.lock.unlock();
            }
        }
    }

    private void replaceAccount(SessionEntry entry, ActorPrincipal principal) {
        Connection previous = entry.connection();
        entry.updatePrincipal(principal);
        entry.setConnection(null);
        long now = clock.millis();
        entry.status = entry.room() == null ? ConnectionStatus.RESERVED : ConnectionStatus.OFFLINE_GRACE;
        entry.lastActiveTs = now;
        entry.releaseAfterTs = now + FIRST_CONNECTION_MS;

        // 换接由本路径负责保留原席，旧连接的关闭回调永远不能补设或延长宽限。
        rooms.disconnected(entry, now);
        if (previous != null) {
            kick(previous, ErrorCode.SESSION_KICKED.message());
        }
    }

    private void sweepEntry(SessionEntry entry, long now) {
        if (entry.principal().expiresAt() <= now) {
            revoke(
                    entry,
                    ForfeitReason.ACTIVE_LEAVE,
                    CloseStatus.POLICY_VIOLATION
            );
            return;
        }

        Connection socket = entry.connection();
        if (entry.status == ConnectionStatus.ONLINE
                && socket != null
                && (!socket.isOpen() || now - entry.lastActiveTs > INACTIVITY_MS)) {
            markOffline(entry, now);
            socket.close(HEARTBEAT_TIMEOUT);
            return;
        }

        if ((entry.status == ConnectionStatus.RESERVED || entry.status == ConnectionStatus.OFFLINE_GRACE)
                && entry.room() == null
                && now >= entry.releaseAfterTs) {
            // 联机名额可以回收，当前 tid 仍保留到撤销或过期，供 HTTP 和下一次握手核对。
            sessions.releaseSlot(entry);
        }
    }

    private boolean isCurrentConnection(
            SessionEntry entry,
            String tokenId,
            Connection socket
    ) {
        Connection current = entry.connection();
        return entry.status == ConnectionStatus.ONLINE
                && entry.activeTokenId().equals(tokenId)
                && current != null
                && current.id().equals(socket.id());
    }

    private void markOffline(SessionEntry entry, long now) {
        entry.setConnection(null);
        entry.status = ConnectionStatus.OFFLINE_GRACE;
        entry.releaseAfterTs = now + LOBBY_GRACE_MS;
        rooms.disconnected(entry, now);
    }

    private void kick(Connection previous, String reason) {
        outbound.send(previous, WsEnvelope.event(
                "SYS_SESSION_KICKED",
                null,
                null,
                null,
                clock.millis(),
                Map.of("reason", reason)
        ));
        previous.close(WsOutboundRouter.SESSION_KICKED);
    }

    private void revoke(
            SessionEntry entry,
            ForfeitReason reason,
            CloseStatus closing
    ) {
        Connection previous = entry.connection();
        try {
            rooms.remove(entry, reason);
        } finally {
            entry.setConnection(null);
            sessions.remove(entry);
            if (previous != null) {
                previous.close(closing);
            }
        }
    }

    /** 登录换接完成时的身份资料和仍属本会话的房间。 */
    public record AccountBinding(ActorPrincipal principal, String activeRoomCode) {
    }
}

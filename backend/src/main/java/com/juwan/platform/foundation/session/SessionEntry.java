package com.juwan.platform.foundation.session;

import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.RoomContext;
import com.juwan.platform.foundation.ws.WsOutboundRouter.Connection;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 当前登录代次及连接状态。连接、凭证和名额变更由身份锁串行化。
 * 房间可在自身锁内用 CAS 释放成员归属，避免反向获取身份锁。
 */
public final class SessionEntry {

    final ReentrantLock lock = new ReentrantLock();
    private final AtomicReference<RoomContext> room = new AtomicReference<>();
    private volatile ActorPrincipal principal;
    private volatile Connection connection;
    ConnectionStatus status;
    long lastActiveTs;
    long releaseAfterTs;

    SessionEntry(ActorPrincipal principal, long now) {
        this.principal = principal;
        reserve(now);
    }

    void reserve(long now) {
        status = ConnectionStatus.RESERVED;
        lastActiveTs = now;
        releaseAfterTs = now + SessionService.FIRST_CONNECTION_MS;
    }

    public ActorPrincipal principal() {
        return principal;
    }

    public String activeTokenId() {
        return principal.tokenId();
    }

    public void updatePrincipal(ActorPrincipal updated) {
        principal = updated;
    }

    public Connection connection() {
        return connection;
    }

    /** 供好友状态与定向通知读取单一连接快照。 */
    public Connection onlineConnection() {
        Connection current = connection;
        return current != null && current.isOpen() ? current : null;
    }

    void setConnection(Connection updated) {
        connection = updated;
    }

    public RoomContext room() {
        return room.get();
    }

    public void attachRoom(RoomContext target) {
        if (!room.compareAndSet(null, target)) {
            throw new IllegalStateException("会话已绑定房间");
        }
    }

    public void detachRoom(RoomContext expected) {
        room.compareAndSet(expected, null);
    }

    enum ConnectionStatus {
        RESERVED,
        ONLINE,
        OFFLINE_GRACE,
        DORMANT
    }
}

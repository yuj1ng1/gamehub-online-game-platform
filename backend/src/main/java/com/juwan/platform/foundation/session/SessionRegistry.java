package com.juwan.platform.foundation.session;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.util.TokenSigner.TokenClaims;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.session.SessionEntry.ConnectionStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;

/** 保存当前凭证代次，原子分配最多 200 个联机名额。 */
@Component
public class SessionRegistry {

    private static final int MAX_CAPACITY = 200;

    private final Clock clock;
    private final int capacity;
    // 已登记条目先持身份锁再改名额。admission 内不等待身份锁或房间锁。
    private final Object admission = new Object();
    private final ConcurrentHashMap<String, SessionEntry> entries = new ConcurrentHashMap<>();
    private final List<ReentrantLock> accountLocks = IntStream.range(0, 128)
            .mapToObj(index -> new ReentrantLock())
            .toList();
    private int occupiedSlots;

    public SessionRegistry(
            Clock clock,
            @Value("${app.max-sessions:200}") int capacity
    ) {
        if (capacity < 1 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("app.max-sessions 须在 1~200 之间");
        }
        this.clock = clock;
        this.capacity = capacity;
    }

    SessionEntry admit(ActorPrincipal principal, boolean unique) {
        synchronized (admission) {
            SessionEntry existing = entries.get(principal.actorId());
            if (existing != null) {
                return unique ? null : existing;
            }
            takeSlot();
            SessionEntry created = new SessionEntry(principal, clock.millis());
            entries.put(principal.actorId(), created);
            return created;
        }
    }

    /** 在身份锁中核对签名载荷与当前登录代次，再执行鉴权后的操作。 */
    public <T> T withActive(TokenClaims claims, Function<SessionEntry, T> action) {
        return withActive(
                claims.aid(),
                claims.tid(),
                entry -> {
                    ActorPrincipal principal = entry.principal();
                    if (!Objects.equals(principal.userId(), claims.uid()) || principal.role() != claims.role()) {
                        throw new BizException(ErrorCode.UNAUTHORIZED);
                    }
                    return action.apply(entry);
                }
        );
    }

    /** 在身份锁中重新校验代次，避免已通过拦截器的旧请求修改换绑后的会话。 */
    public <T> T withActive(ActorPrincipal principal, Function<SessionEntry, T> action) {
        return withActive(
                principal.actorId(),
                principal.tokenId(),
                action
        );
    }

    /** HTTP 入房同样需要联机名额，校验失败时归还本次预留。 */
    public <T> T withRoomAdmission(ActorPrincipal principal, Function<SessionEntry, T> action) {
        return withActive(principal, entry -> {
            boolean reserved = reserveSlot(entry);
            try {
                return action.apply(entry);
            } finally {
                if (reserved && entry.room() == null) {
                    releaseSlot(entry);
                }
            }
        });
    }

    /** 在身份锁中操作仍登记的条目，允许无连接或无联机名额。 */
    public void ifCurrent(String actorId, Consumer<SessionEntry> action) {
        SessionEntry entry = entries.get(actorId);
        if (entry == null) {
            return;
        }

        entry.lock.lock();
        try {
            if (isRegistered(entry)) {
                action.accept(entry);
            }
        } finally {
            entry.lock.unlock();
        }
    }

    private <T> T withActive(
            String actorId,
            String tokenId,
            Function<SessionEntry, T> action
    ) {
        SessionEntry entry = entries.get(actorId);
        if (entry == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }

        entry.lock.lock();
        try {
            if (!isRegistered(entry) || entry.principal().expiresAt() <= clock.millis()) {
                throw new BizException(ErrorCode.UNAUTHORIZED);
            }
            if (!entry.activeTokenId().equals(tokenId)) {
                throw new BizException(ErrorCode.SESSION_KICKED);
            }
            return action.apply(entry);
        } finally {
            entry.lock.unlock();
        }
    }

    /** 查询账号的当前会话快照，供在线状态和定向发送使用。 */
    public SessionEntry accountSession(long userId) {
        SessionEntry entry = entries.get("U_" + userId);
        return entry == null || entry.principal().expiresAt() <= clock.millis() ? null : entry;
    }

    /** 登录发证与治理使用同一账户锁，即使账号尚无会话也可串行更新。 */
    public <T> T withAccountLifecycle(long userId, Function<SessionEntry, T> action) {
        ReentrantLock account = accountLocks.get(Math.floorMod(userId, accountLocks.size()));
        account.lock();
        try {
            SessionEntry entry = entries.get("U_" + userId);
            if (entry == null) {
                return action.apply(null);
            }

            // 先持账户锁，再持现有身份锁。房间锁永远在身份锁之后获取。
            entry.lock.lock();
            try {
                return action.apply(isRegistered(entry) ? entry : null);
            } finally {
                entry.lock.unlock();
            }
        } finally {
            account.unlock();
        }
    }

    boolean isRegistered(SessionEntry entry) {
        return entries.get(entry.principal().actorId()) == entry;
    }

    /** 持身份锁调用。已有名额的首连、换接和宽限期重连直接复用。 */
    public boolean reserveSlot(SessionEntry entry) {
        if (entry.status != ConnectionStatus.DORMANT) {
            return false;
        }
        synchronized (admission) {
            takeSlot();
            entry.reserve(clock.millis());
            return true;
        }
    }

    void releaseSlot(SessionEntry entry) {
        synchronized (admission) {
            entry.status = ConnectionStatus.DORMANT;
            occupiedSlots--;
        }
    }

    void remove(SessionEntry entry) {
        synchronized (admission) {
            if (entries.remove(entry.principal().actorId(), entry) && entry.status != ConnectionStatus.DORMANT) {
                occupiedSlots--;
            }
        }
    }

    private void takeSlot() {
        if (occupiedSlots >= capacity) {
            throw new BizException(ErrorCode.SESSION_CAPACITY_FULL);
        }
        occupiedSlots++;
    }

    List<SessionEntry> entries() {
        return List.copyOf(entries.values());
    }

    public int size() {
        synchronized (admission) {
            return occupiedSlots;
        }
    }
}

package com.juwan.platform.foundation.session;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.util.TokenSigner.TokenClaims;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** 原子分配最多 200 个名额，现有身份换绑与重连沿用同一个 Entry。 */
@Component
@RequiredArgsConstructor
public class SessionRegistry {

    private static final int CAPACITY = 200;

    private final Clock clock;
    private final Object admission = new Object();
    private final ConcurrentHashMap<String, SessionEntry> entries = new ConcurrentHashMap<>();

    SessionEntry admit(ActorPrincipal principal, boolean unique) {
        synchronized (admission) {
            SessionEntry existing = entries.get(principal.actorId());
            if (existing != null) {
                return unique ? null : existing;
            }
            if (entries.size() >= CAPACITY) {
                throw new BizException(ErrorCode.SESSION_CAPACITY_FULL);
            }

            SessionEntry created = new SessionEntry(principal, clock.millis());
            entries.put(principal.actorId(), created);
            return created;
        }
    }

    public ActorPrincipal authorize(TokenClaims claims) {
        return withActive(
                claims.aid(),
                claims.tid(),
                entry -> {
                    ActorPrincipal principal = entry.principal();
                    if (!Objects.equals(principal.userId(), claims.uid()) || principal.role() != claims.role()) {
                        throw new BizException(ErrorCode.UNAUTHORIZED);
                    }
                    return principal;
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

    boolean isRegistered(SessionEntry entry) {
        return entries.get(entry.principal().actorId()) == entry;
    }

    SessionEntry find(String actorId) {
        return entries.get(actorId);
    }

    void release(SessionEntry entry) {
        synchronized (admission) {
            entries.remove(entry.principal().actorId(), entry);
        }
    }

    List<SessionEntry> entries() {
        return List.copyOf(entries.values());
    }

    public int size() {
        return entries.size();
    }
}

package com.juwan.platform.social.friend;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.InputSanitizer;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.SysUser;
import com.juwan.platform.foundation.auth.mapper.SysUserMapper;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.room.RoomService.AccountPresence;
import com.juwan.platform.foundation.room.RoomService.PresenceState;
import com.juwan.platform.foundation.session.SessionEntry;
import com.juwan.platform.foundation.session.SessionRegistry;
import com.juwan.platform.foundation.ws.WsEnvelope;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import com.juwan.platform.social.friend.UserFriendship.Status;
import com.juwan.platform.social.friend.mapper.UserFriendshipMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** 维护好友双向关系与实时在线状态，写入前按 ID 顺序锁住双方的用户行。 */
@Service
@RequiredArgsConstructor
public class FriendService {

    private static final int FRIEND_LIMIT = 100;

    private final UserFriendshipMapper friendships;
    private final SysUserMapper users;
    private final SessionRegistry sessions;
    private final RoomService rooms;
    private final WsOutboundRouter outbound;
    private final Clock clock;

    public SearchResult search(long userId, String keyword) {
        String exact = InputSanitizer.sanitize(keyword);
        if (exact.isEmpty() || exact.length() > 19) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请输入完整用户名或用户 ID");
        }

        SysUser user = users.selectOne(Wrappers.lambdaQuery(SysUser.class)
                .eq(SysUser::getRole, Role.USER)
                .eq(SysUser::getUsername, exact));
        if (user == null && exact.matches("[0-9]+")) {
            try {
                user = users.selectById(Long.parseLong(exact));
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        if (user == null || user.getRole() != Role.USER) {
            return null;
        }

        UserFriendship existing = friendships.pair(userId, user.getId());
        String state = existing != null && (existing.getStatus() == Status.PENDING
                || existing.getStatus() == Status.ACCEPTED) ? existing.getStatus().name() : "NONE";
        return new SearchResult(
                user.getId(),
                user.getUsername(),
                user.getNickname(),
                user.getAvatarCode(),
                state
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long request(long senderId, long targetId) {
        SysUser sender = lockUsers(senderId, targetId);
        UserFriendship row = friendships.pair(senderId, targetId);
        if (row != null && (row.getStatus() == Status.PENDING || row.getStatus() == Status.ACCEPTED)) {
            throw conflict();
        }
        requireCapacity(senderId, targetId);

        boolean created = row == null;
        UserFriendship request = created ? new UserFriendship() : row;
        request.setRequesterId(senderId);
        request.setAddresseeId(targetId);
        request.setStatus(Status.PENDING);
        request.setUpdatedAt(ClockUtil.toBusinessTime(clock.instant()));
        try {
            if (created) {
                friendships.insert(request);
            } else {
                friendships.updateById(request);
            }
        } catch (DuplicateKeyException exception) {
            throw conflict();
        }

        FriendRequest notice = requestView(request, sender);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                notifyRequest(targetId, notice);
            }
        });
        return request.getId();
    }

    public List<FriendRequest> pending(long userId) {
        List<UserFriendship> rows = friendships.selectList(Wrappers.lambdaQuery(UserFriendship.class)
                .eq(UserFriendship::getAddresseeId, userId)
                .eq(UserFriendship::getStatus, Status.PENDING)
                .orderByDesc(UserFriendship::getUpdatedAt, UserFriendship::getId));
        Map<Long, SysUser> accounts = accounts(rows.stream().map(UserFriendship::getRequesterId).toList());
        return rows.stream()
                .filter(request -> accounts.containsKey(request.getRequesterId()))
                .map(request -> requestView(request, accounts.get(request.getRequesterId())))
                .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void handle(
            long targetId,
            long requestId,
            Action action
    ) {
        if (action == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择同意或拒绝");
        }
        UserFriendship observed = friendships.selectById(requestId);
        if (observed == null || observed.getAddresseeId() != targetId || observed.getStatus() != Status.PENDING) {
            throw conflict();
        }

        long senderId = observed.getRequesterId();
        lockUsers(senderId, targetId);
        UserFriendship latest = friendships.pair(senderId, targetId);
        if (latest == null || latest.getAddresseeId() != targetId || latest.getStatus() != Status.PENDING) {
            throw conflict();
        }
        if (action == Action.ACCEPT) {
            requireCapacity(senderId, targetId);
        }

        changeStatus(latest, action == Action.ACCEPT ? Status.ACCEPTED : Status.REJECTED);
    }

    public List<Friend> list(long userId) {
        List<Long> ids = friendships.selectList(Wrappers.lambdaQuery(UserFriendship.class)
                        .eq(UserFriendship::getStatus, Status.ACCEPTED)
                        .and(q -> q.eq(UserFriendship::getRequesterId, userId)
                                .or()
                                .eq(UserFriendship::getAddresseeId, userId)))
                .stream()
                .map(row -> row.other(userId))
                .toList();
        Map<Long, SysUser> accounts = accounts(ids);
        return accounts.values().stream()
                .sorted(Comparator.comparingLong(SysUser::getId))
                .map(this::friendView)
                .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void remove(long userId, long friendId) {
        lockUsers(userId, friendId);
        UserFriendship row = friendships.pair(userId, friendId);
        if (row != null && row.getStatus() == Status.ACCEPTED) {
            changeStatus(row, Status.DELETED);
        }
    }

    /** 持共享锁执行准入，解除好友要等本次验票和入座离开房间锁。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public <T> T withAccepted(
            long senderId,
            long targetId,
            Supplier<T> action
    ) {
        UserFriendship row = friendships.sharePair(senderId, targetId);
        if (row == null || row.getStatus() != Status.ACCEPTED) {
            throw new BizException(ErrorCode.INVITE_INVALID_OR_EXPIRED);
        }
        return action.get();
    }

    private SysUser lockUsers(long firstId, long secondId) {
        if (firstId == secondId || firstId <= 0 || secondId <= 0) {
            throw conflict();
        }

        // 申请、处理和删除共享用户行锁。同一用户的不同申请也不能同时越过上限。
        SysUser lower = users.lockAccount(Math.min(firstId, secondId));
        SysUser higher = users.lockAccount(Math.max(firstId, secondId));
        if (lower == null || higher == null || lower.getRole() != Role.USER || higher.getRole() != Role.USER) {
            throw conflict();
        }
        return firstId == lower.getId() ? lower : higher;
    }

    private void requireCapacity(long firstId, long secondId) {
        if (acceptedCount(firstId) >= FRIEND_LIMIT || acceptedCount(secondId) >= FRIEND_LIMIT) {
            throw conflict();
        }
    }

    private long acceptedCount(long userId) {
        return friendships.selectCount(Wrappers.lambdaQuery(UserFriendship.class)
                .eq(UserFriendship::getStatus, Status.ACCEPTED)
                .and(q -> q.eq(UserFriendship::getRequesterId, userId)
                        .or()
                        .eq(UserFriendship::getAddresseeId, userId)));
    }

    private void changeStatus(UserFriendship row, Status status) {
        friendships.update(Wrappers.lambdaUpdate(UserFriendship.class)
                .eq(UserFriendship::getId, row.getId())
                .set(UserFriendship::getStatus, status));
    }

    private Map<Long, SysUser> accounts(List<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return users.selectList(Wrappers.lambdaQuery(SysUser.class)
                        .select(SysUser::getId, SysUser::getNickname, SysUser::getAvatarCode)
                        .in(SysUser::getId, ids)
                        .eq(SysUser::getRole, Role.USER))
                .stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
    }

    private Friend friendView(SysUser user) {
        AccountPresence presence = rooms.accountPresence(sessions.accountSession(user.getId()));
        return new Friend(
                user.getId(),
                user.getNickname(),
                user.getAvatarCode(),
                presence.onlineState(),
                presence.gameCode(),
                presence.gameName()
        );
    }

    private FriendRequest requestView(UserFriendship row, SysUser sender) {
        return new FriendRequest(
                row.getId(),
                sender.getId(),
                sender.getNickname(),
                sender.getAvatarCode(),
                row.getUpdatedAt()
        );
    }

    private void notifyRequest(long targetId, FriendRequest request) {
        SessionEntry target = sessions.accountSession(targetId);
        if (target != null && target.principal().role() == Role.USER) {
            outbound.send(target.onlineConnection(), WsEnvelope.event(
                    "SOCIAL_FRIEND_REQUEST",
                    null,
                    null,
                    null,
                    clock.millis(),
                    request
            ));
        }
    }

    private BizException conflict() {
        return new BizException(ErrorCode.FRIEND_LIMIT_OR_DUPLICATE);
    }

    public enum Action {
        ACCEPT,
        REJECT
    }

    /** 只向发送方返回搜索所需的账号公开资料和关系态。 */
    public record SearchResult(
            long userId,
            String username,
            String nickname,
            String avatarCode,
            String relation
    ) {
    }

    /** 待处理申请同时用于 HTTP 补拉和定向推送。 */
    public record FriendRequest(
            long requestId,
            long fromUserId,
            String fromNickname,
            String fromAvatarCode,
            LocalDateTime updatedAt
    ) {
    }

    /** 好友列表不返回房间码或账号私密字段。 */
    public record Friend(
            long userId,
            String nickname,
            String avatarCode,
            PresenceState onlineState,
            GameCode gameCode,
            String gameName
    ) {
    }

}

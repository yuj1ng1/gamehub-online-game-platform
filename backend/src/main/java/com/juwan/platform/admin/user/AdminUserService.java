package com.juwan.platform.admin.user;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.juwan.platform.admin.AdminFields;
import com.juwan.platform.admin.audit.AdminAuditLog;
import com.juwan.platform.admin.audit.AdminAuditLogMapper.Action;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.api.PageResult;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.AuthService.Ban;
import com.juwan.platform.foundation.auth.SysUser;
import com.juwan.platform.foundation.auth.SysUser.Status;
import com.juwan.platform.foundation.auth.mapper.SysUserMapper;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.room.RoomService.AccountPresence;
import com.juwan.platform.foundation.room.RoomService.PresenceState;
import com.juwan.platform.foundation.session.SessionRegistry;
import com.juwan.platform.foundation.session.SessionService;
import com.juwan.platform.social.stats.mapper.GameStatsMapper;
import com.juwan.platform.social.stats.mapper.GameStatsMapper.UserTotal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 管理账号状态，事务提交后在同一身份锁内更新禁言或撤销连接。 */
@Service
public class AdminUserService {

    private static final LocalDateTime PERMANENT_UNTIL = LocalDateTime.of(
            9999,
            12,
            31,
            0,
            0
    );

    private final SysUserMapper users;
    private final GameStatsMapper stats;
    private final SessionRegistry sessions;
    private final SessionService lifecycle;
    private final RoomService rooms;
    private final AdminAuditLog audit;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public AdminUserService(
            SysUserMapper users,
            GameStatsMapper stats,
            SessionRegistry sessions,
            SessionService lifecycle,
            RoomService rooms,
            AdminAuditLog audit,
            Clock clock,
            PlatformTransactionManager manager
    ) {
        this.users = users;
        this.stats = stats;
        this.sessions = sessions;
        this.lifecycle = lifecycle;
        this.rooms = rooms;
        this.audit = audit;
        this.clock = clock;
        this.transaction = new TransactionTemplate(manager);
    }

    public PageResult<Account> list(Filter filter) {
        Page<SysUser> page = AdminFields.page(filter.page(), filter.size());
        String keyword = filter.keyword() == null ? "" : filter.keyword().strip();
        users.selectPage(page, Wrappers.lambdaQuery(SysUser.class)
                .select(
                        SysUser::getId,
                        SysUser::getUsername,
                        SysUser::getNickname,
                        SysUser::getAvatarCode,
                        SysUser::getRole,
                        SysUser::getStatus,
                        SysUser::getMuteUntil,
                        SysUser::getBanUntil,
                        SysUser::getBanReason
                )
                .and(!keyword.isEmpty(), q -> q.like(SysUser::getUsername, keyword)
                        .or()
                        .like(SysUser::getNickname, keyword))
                .eq(filter.role() != null, SysUser::getRole, filter.role())
                .eq(filter.status() != null, SysUser::getStatus, filter.status())
                .orderByDesc(SysUser::getId));

        List<Long> ids = page.getRecords().stream().map(SysUser::getId).toList();
        Map<Long, Long> totals = ids.isEmpty() ? Map.of() : stats.totals(ids).stream()
                .collect(Collectors.toMap(UserTotal::userId, UserTotal::totalMatches));
        List<Account> accounts = page.getRecords().stream()
                .map(user -> view(user, totals.getOrDefault(user.getId(), 0L)))
                .toList();

        return new PageResult<>(
                page.getCurrent(),
                page.getSize(),
                page.getTotal(),
                accounts
        );
    }

    public void mute(
            long adminId,
            long userId,
            Moderation input
    ) {
        LocalDateTime until = until(input.durationType(), true);
        String reason = reason(input.reason(), 255);
        sessions.withAccountLifecycle(userId, entry -> {
            transaction.executeWithoutResult(status -> {
                SysUser before = requireUser(userId);
                requireModeratableUser(before, adminId);
                users.update(Wrappers.lambdaUpdate(SysUser.class)
                        .eq(SysUser::getId, userId)
                        .set(SysUser::getMuteUntil, until));
                audit.append(
                        adminId,
                        Action.USER_MUTE,
                        "USER",
                        userId,
                        reason,
                        new TimeChange(before.getMuteUntil(), until)
                );
            });

            if (entry != null) {
                rooms.profileUpdated(entry, entry.principal().withMuteUntil(until));
            }
            return null;
        });
    }

    public void ban(
            long adminId,
            long userId,
            Moderation input
    ) {
        LocalDateTime until = until(input.durationType(), false);
        String reason = reason(input.reason(), 128);
        changeBan(
                adminId,
                userId,
                reason,
                new Ban(reason, until)
        );
    }

    public void unban(
            long adminId,
            long userId,
            String rawReason
    ) {
        changeBan(
                adminId,
                userId,
                reason(rawReason, 255),
                null
        );
    }

    private void changeBan(
            long adminId,
            long userId,
            String reason,
            Ban ban
    ) {
        Status next = ban == null ? Status.NORMAL : Status.BANNED;
        sessions.withAccountLifecycle(userId, entry -> {
            transaction.executeWithoutResult(status -> {
                SysUser before = requireUser(userId);
                if (ban != null) {
                    requireModeratableUser(before, adminId);
                }
                users.update(Wrappers.lambdaUpdate(SysUser.class)
                        .eq(SysUser::getId, userId)
                        .set(SysUser::getStatus, next)
                        .set(SysUser::getBanUntil, ban == null ? null : ban.banUntil())
                        .set(SysUser::getBanReason, ban == null ? null : ban.banReason()));
                audit.append(
                        adminId,
                        ban == null ? Action.USER_UNBAN : Action.USER_BAN,
                        "USER",
                        userId,
                        reason,
                        new BanChange(
                                before.getStatus(),
                                next,
                                ban == null ? null : ban.banUntil()
                        )
                );
            });

            // 此时新登录尚不能签发凭证，当前连接也不能继续发送命令或重连。
            if (entry != null && ban != null) {
                lifecycle.revokeBanned(entry, ban);
            }
            return null;
        });
    }

    private void requireModeratableUser(SysUser user, long adminId) {
        // 防止单管理员误封自己后失去后台访问权限。
        if (user.getRole() == Role.ADMIN || Objects.equals(user.getId(), adminId)) {
            throw new BizException(ErrorCode.ADMIN_CONFLICT, "不能对管理员账号执行禁言或封禁");
        }
    }

    private SysUser requireUser(long id) {
        SysUser user = users.lockAccount(id);
        if (user == null) {
            throw new BizException(ErrorCode.ADMIN_CONFLICT, "账号不存在");
        }
        return user;
    }

    private LocalDateTime until(String duration, boolean mute) {
        LocalDateTime now = ClockUtil.toBusinessTime(clock.instant());
        if (duration == null || (!mute && ("NONE".equals(duration) || "1H".equals(duration)))) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择有效的处置期限");
        }
        return switch (duration) {
            case "1H" -> now.plusHours(1);
            case "24H" -> now.plusHours(24);
            case "7D" -> now.plusDays(7);
            case "PERMANENT" -> PERMANENT_UNTIL;
            case "NONE" -> null;
            default -> throw new BizException(ErrorCode.PARAM_INVALID, "请选择有效的处置期限");
        };
    }

    private String reason(String raw, int max) {
        return AdminFields.text(
                raw,
                "处置原因",
                max,
                true
        );
    }

    private Account view(SysUser user, long total) {
        AccountPresence presence = rooms.accountPresence(sessions.accountSession(user.getId()));
        return new Account(
                user.getId(),
                user.getUsername(),
                user.getNickname(),
                user.getAvatarCode(),
                user.getRole(),
                user.getStatus(),
                user.getMuteUntil(),
                user.getBanUntil(),
                user.getBanReason(),
                presence.onlineState(),
                presence.gameCode(),
                presence.gameName(),
                presence.playingUndercover(),
                total
        );
    }

    public record Filter(
            String keyword,
            Status status,
            Role role,
            int page,
            int size
    ) {
    }

    public record Moderation(String durationType, String reason) {
    }

    /** 管理列表只返回公开身份、处置状态和统计摘要。 */
    public record Account(
            long userId,
            String username,
            String nickname,
            String avatarCode,
            Role role,
            Status status,
            LocalDateTime muteUntil,
            LocalDateTime banUntil,
            String banReason,
            PresenceState onlineState,
            GameCode gameCode,
            String gameName,
            boolean playingUndercover,
            long totalMatches
    ) {
    }

    private record TimeChange(LocalDateTime before, LocalDateTime after) {
    }

    private record BanChange(
            Status before,
            Status after,
            LocalDateTime until
    ) {
    }
}

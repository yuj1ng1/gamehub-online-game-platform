package com.juwan.platform.foundation.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.RateLimiterRegistry.Rule;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.CodeGenerator;
import com.juwan.platform.common.util.TokenSigner;
import com.juwan.platform.common.util.TokenSigner.IssuedToken;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.mapper.SysUserMapper;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.session.SessionEntry;
import com.juwan.platform.foundation.session.SessionRegistry;
import com.juwan.platform.foundation.session.SessionService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;

/** 处理认证、账号资料和密码，账号入库与内存会话各按唯一身份校验。 */
@Service
@RequiredArgsConstructor
public class AuthService {

    private final Clock clock;
    private final AccountFields fields;
    private final BCryptPasswordEncoder encoder;
    private final SysUserMapper users;
    private final TokenSigner signer;
    private final SessionRegistry sessions;
    private final SessionService lifecycle;
    private final RoomService rooms;
    private final RateLimiterRegistry limiter;
    private String missingUserHash;

    @PostConstruct
    void initializeTimingHash() {
        missingUserHash = encoder.encode(CodeGenerator.tokenId());
    }

    public Login guest(GuestInput input, String ip) {
        limiter.acquire(Rule.ENTER, ip);
        String nickname = fields.nickname(input.nickname());
        String avatar = fields.avatar(input.avatarCode());

        while (true) {
            String actorId = CodeGenerator.guestActorId();
            String tokenId = CodeGenerator.tokenId();
            IssuedToken token = signer.issue(
                    tokenId,
                    actorId,
                    null,
                    Role.GUEST
            );
            ActorPrincipal principal = new ActorPrincipal(
                    actorId,
                    null,
                    Role.GUEST,
                    tokenId,
                    token.expiresAt(),
                    nickname,
                    avatar,
                    null
            );
            if (lifecycle.openGuest(principal)) {
                return loginView(
                        principal,
                        token,
                        null
                );
            }
        }
    }

    public void register(RegisterInput input, String ip) {
        limiter.acquire(Rule.REGISTER, ip);
        String username = fields.username(input.username());
        String nickname = fields.nickname(input.nickname());
        String avatar = fields.avatar(input.avatarCode());
        fields.requirePassword(input.password(), "password");

        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPasswordHash(encoder.encode(input.password()));
        user.setNickname(nickname);
        user.setAvatarCode(avatar);
        user.setRole(Role.USER);
        user.setStatus(SysUser.Status.NORMAL);
        try {
            users.insert(user);
        } catch (DuplicateKeyException exception) {
            throw AccountFields.fieldError("username", "用户名已存在");
        }
    }

    public Login login(LoginInput input, String ip) {
        limiter.acquire(Rule.ENTER, ip);
        if (!fields.isUsername(input.username()) || !fields.isPassword(input.password(), 6)) {
            throw invalidLogin();
        }

        SysUser user = users.selectOne(Wrappers.<SysUser>lambdaQuery().eq(SysUser::getUsername, input.username()));
        boolean matches = encoder.matches(input.password(), user == null ? missingUserHash : user.getPasswordHash());
        if (user == null || !matches) {
            throw invalidLogin();
        }
        return sessions.withAccountLifecycle(user.getId(), entry -> {
            // 哈希计算在锁外完成。锁内重读以使用最新的封禁、禁言和密码状态。
            SysUser current = users.selectById(user.getId());
            if (current == null || !current.getPasswordHash().equals(user.getPasswordHash())) {
                throw invalidLogin();
            }
            return bindLogin(requireUnbanned(current));
        });
    }

    private Login bindLogin(SysUser user) {
        String actorId = "U_" + user.getId();
        String tokenId = CodeGenerator.tokenId();
        IssuedToken token = signer.issue(
                tokenId,
                actorId,
                user.getId(),
                user.getRole()
        );
        ActorPrincipal principal = new ActorPrincipal(
                actorId,
                user.getId(),
                user.getRole(),
                tokenId,
                token.expiresAt(),
                user.getNickname(),
                user.getAvatarCode(),
                user.getMuteUntil()
        );
        users.update(Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, user.getId())
                .set(SysUser::getLastLoginAt, ClockUtil.toBusinessTime(clock.instant())));
        SessionService.AccountBinding binding = lifecycle.openAccount(principal);
        return loginView(
                binding.principal(),
                token,
                binding.activeRoomCode()
        );
    }

    public ActorPrincipal authenticate(String token) {
        return sessions.withActive(signer.verify(token), this::requireUsableSession);
    }

    /** 在同一身份锁内校验凭证与封禁状态，握手放行前预留联机名额。 */
    public ActorPrincipal authenticateHandshake(String token) {
        return sessions.withActive(signer.verify(token), entry -> {
            ActorPrincipal principal = requireUsableSession(entry);
            sessions.reserveSlot(entry);
            return principal;
        });
    }

    public Profile profile(ActorPrincipal principal) {
        requireAccount(principal);
        return sessions.withActive(principal, entry -> toProfile(requireUsableUser(entry)));
    }

    public Profile updateProfile(ActorPrincipal principal, ProfileInput update) {
        requireAccount(principal);
        String nickname = update.nickname() == null ? null : fields.nickname(update.nickname());
        String avatar = update.avatarCode() == null ? null : fields.avatar(update.avatarCode());
        return sessions.withActive(principal, entry -> {
            SysUser user = requireUsableUser(entry);
            if (nickname != null || avatar != null) {
                users.update(Wrappers.<SysUser>lambdaUpdate()
                        .eq(SysUser::getId, user.getId())
                        .set(
                                nickname != null,
                                SysUser::getNickname,
                                nickname
                        )
                        .set(
                                avatar != null,
                                SysUser::getAvatarCode,
                                avatar
                        ));

                if (nickname != null) {
                    user.setNickname(nickname);
                }
                if (avatar != null) {
                    user.setAvatarCode(avatar);
                }
                rooms.profileUpdated(entry, entry.principal().withProfile(user.getNickname(), user.getAvatarCode()));
            }
            return toProfile(user);
        });
    }

    public void changePassword(ActorPrincipal principal, PasswordInput input) {
        requireAccount(principal);
        fields.requirePassword(input.newPassword(), "newPassword");
        sessions.withActive(principal, entry -> {
            SysUser user = requireUsableUser(entry);
            if (!fields.isPassword(input.oldPassword(), 6)
                    || !encoder.matches(input.oldPassword(), user.getPasswordHash())) {
                throw AccountFields.fieldError("oldPassword", "原密码不正确");
            }

            int changed = users.update(Wrappers.<SysUser>lambdaUpdate()
                    .eq(SysUser::getId, user.getId())
                    .eq(SysUser::getPasswordHash, user.getPasswordHash())
                    .set(SysUser::getPasswordHash, encoder.encode(input.newPassword())));
            if (changed == 0) {
                throw AccountFields.fieldError("oldPassword", "密码已变更，请重新输入");
            }
            return null;
        });
    }

    private ActorPrincipal requireUsableSession(SessionEntry entry) {
        ActorPrincipal principal = entry.principal();
        if (principal.userId() != null) {
            requireUsableUser(entry);
        }
        return principal;
    }

    private SysUser requireUsableUser(SessionEntry entry) {
        SysUser user = requireUser(entry.principal());
        Ban ban = revokeIfBanned(entry, user);
        if (ban == null) {
            return user;
        }
        if (isBanActive(ban.banUntil())) {
            throw banned(ban);
        }
        throw new BizException(ErrorCode.UNAUTHORIZED);
    }

    private Ban revokeIfBanned(SessionEntry entry, SysUser user) {
        if (user.getStatus() != SysUser.Status.BANNED) {
            return null;
        }
        Ban ban = new Ban(user.getBanReason(), user.getBanUntil());
        lifecycle.revokeBanned(entry, ban);
        return ban;
    }

    private SysUser requireUnbanned(SysUser account) {
        SysUser current = account;
        while (current.getStatus() == SysUser.Status.BANNED) {
            // 锁内重读封禁状态，避免登录查询的旧结果撤销解封后刚签发的凭证。
            sessions.ifCurrent("U_" + current.getId(), entry -> revokeIfBanned(entry, requireUser(entry.principal())));
            LocalDateTime until = current.getBanUntil();
            if (isBanActive(until)) {
                throw banned(new Ban(current.getBanReason(), until));
            }

            // 条件更新避免迟到的登录请求覆盖新的封禁截止时间。
            int changed = users.update(Wrappers.<SysUser>lambdaUpdate()
                    .eq(SysUser::getId, current.getId())
                    .eq(SysUser::getStatus, SysUser.Status.BANNED)
                    .eq(SysUser::getBanUntil, until)
                    .set(SysUser::getStatus, SysUser.Status.NORMAL)
                    .set(SysUser::getBanUntil, null)
                    .set(SysUser::getBanReason, null));
            if (changed > 0) {
                current.setStatus(SysUser.Status.NORMAL);
                current.setBanUntil(null);
                current.setBanReason(null);
                break;
            }
            current = users.selectById(current.getId());
            if (current == null) {
                throw new BizException(ErrorCode.UNAUTHORIZED);
            }
        }
        return current;
    }

    private boolean isBanActive(LocalDateTime until) {
        return until == null || until.isAfter(ClockUtil.toBusinessTime(clock.instant()));
    }

    private BizException banned(Ban ban) {
        return new BizException(
                ErrorCode.ACCOUNT_BANNED,
                null,
                ban
        );
    }

    private void requireAccount(ActorPrincipal principal) {
        if (principal.role() == Role.GUEST) {
            throw new BizException(ErrorCode.FORBIDDEN_ROLE);
        }
    }

    private SysUser requireUser(ActorPrincipal principal) {
        SysUser user = users.selectById(principal.userId());
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return user;
    }

    private BizException invalidLogin() {
        return new BizException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
    }

    private Login loginView(
            ActorPrincipal principal,
            IssuedToken token,
            String roomCode
    ) {
        return new Login(
                token.accessToken(),
                principal.actorId(),
                principal.role(),
                principal.nickname(),
                principal.avatarCode(),
                token.expiresAt(),
                principal.muteUntil(),
                roomCode
        );
    }

    private Profile toProfile(SysUser user) {
        return new Profile(
                "U_" + user.getId(),
                user.getId(),
                user.getUsername(),
                user.getRole(),
                user.getNickname(),
                user.getAvatarCode(),
                user.getMuteUntil()
        );
    }

    /** 游客的名称和所选的预设头像。 */
    public record GuestInput(String nickname, String avatarCode) {
    }

    /** 普通账号注册字段，服务端固定赋予 USER 角色。 */
    public record RegisterInput(
            String username,
            String password,
            String nickname,
            String avatarCode
    ) {
    }

    /** USER 和 ADMIN 共用的账号登录字段。 */
    public record LoginInput(String username, String password) {
    }

    /** 个人资料可更新的公开字段，缺省值保留当前资料。 */
    public record ProfileInput(String nickname, String avatarCode) {
    }

    /** 修改密码时同时校验原密码与新密码。 */
    public record PasswordInput(String oldPassword, String newPassword) {
    }

    /** 账号或游客凭证响应，字符串表示不包含凭证明文。 */
    public record Login(
            String accessToken,
            String actorId,
            Role role,
            String nickname,
            String avatarCode,
            long expiresAt,
            LocalDateTime muteUntil,
            String activeRoomCode
    ) {

        @Override
        public String toString() {
            return "Login[role=" + role + ", expiresAt=" + expiresAt + "]";
        }
    }

    /** 登录账号可读取的个人资料。 */
    public record Profile(
            String actorId,
            Long userId,
            String username,
            Role role,
            String nickname,
            String avatarCode,
            LocalDateTime muteUntil
    ) {
    }

    /** 封禁响应携带可展示原因及北京时间截止时刻。 */
    public record Ban(String banReason, LocalDateTime banUntil) {
    }
}

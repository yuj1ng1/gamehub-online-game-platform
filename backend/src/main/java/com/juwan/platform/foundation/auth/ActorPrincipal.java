package com.juwan.platform.foundation.auth;

import com.juwan.platform.common.util.TokenSigner.Role;

import java.time.LocalDateTime;

/** 一次登录的身份代次及公开资料，资料修改时以新实例原子替换。 */
public record ActorPrincipal(
        String actorId,
        Long userId,
        Role role,
        String tokenId,
        long expiresAt,
        String nickname,
        String avatarCode,
        LocalDateTime muteUntil
) {

    public boolean isMuted(LocalDateTime now) {
        return muteUntil != null && muteUntil.isAfter(now);
    }

    public ActorPrincipal withProfile(String newNickname, String newAvatarCode) {
        return new ActorPrincipal(
                actorId,
                userId,
                role,
                tokenId,
                expiresAt,
                newNickname,
                newAvatarCode,
                muteUntil
        );
    }

    public ActorPrincipal withMuteUntil(LocalDateTime until) {
        return new ActorPrincipal(
                actorId,
                userId,
                role,
                tokenId,
                expiresAt,
                nickname,
                avatarCode,
                until
        );
    }
}

package com.juwan.platform.foundation.room;

import com.juwan.platform.common.util.TokenSigner.Role;

import java.util.List;

/** 开局时冻结对局号、起始时刻和参与名单，退房或资料修改不回写该名单。 */
public record MatchStartContext(
        String matchNo,
        long startedAtTs,
        List<Participant> participants
) {

    public MatchStartContext {
        participants = List.copyOf(participants);
    }

    /** 冻结开局身份以保留结算所需的账号类别与显示快照。 */
    public record Participant(
            int seatNo,
            String actorId,
            Long userId,
            Role platformRole,
            String nickname,
            String avatarCode
    ) {
    }
}

package com.juwan.platform.social.friend;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 每个无方向用户对只有一条持久化关系，拒绝或删除后可以重新申请。 */
@Getter
@Setter
@TableName("user_friendship")
public class UserFriendship {

    @TableId(type = IdType.AUTO)
    private Long id;
    private long requesterId;
    private long addresseeId;
    private Status status;
    private LocalDateTime updatedAt;

    public enum Status {
        PENDING,
        ACCEPTED,
        REJECTED,
        DELETED
    }

    public long other(long userId) {
        return requesterId == userId ? addresseeId : requesterId;
    }
}

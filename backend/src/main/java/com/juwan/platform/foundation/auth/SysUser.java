package com.juwan.platform.foundation.auth;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.juwan.platform.common.util.TokenSigner.Role;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** sys_user 的持久化实体，不直接用于任何 HTTP 或 WS 输出。 */
@Getter
@Setter
@TableName("sys_user")
public class SysUser {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String username;
    private String passwordHash;
    private String nickname;
    private String avatarCode;
    private Role role;
    private Status status;
    private LocalDateTime muteUntil;
    private LocalDateTime banUntil;
    private String banReason;
    private LocalDateTime lastLoginAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** 数据库账号状态。 */
    public enum Status {
        NORMAL,
        BANNED
    }
}

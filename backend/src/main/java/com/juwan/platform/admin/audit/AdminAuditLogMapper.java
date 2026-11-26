package com.juwan.platform.admin.audit;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/** 审计表仅暴露追加与读取操作。 */
@Mapper
public interface AdminAuditLogMapper {

    @Insert("""
            INSERT INTO admin_audit_log (admin_user_id, action_type, target_type, target_id, reason, detail_json)
            VALUES (#{adminUserId}, #{actionType}, #{targetType}, #{targetId}, #{reason}, #{detailJson,jdbcType=VARCHAR})
            """)
    void append(Append row);

    @Select("""
            SELECT l.id, l.admin_user_id, u.username, l.action_type, l.target_type,
                   l.target_id, l.reason, l.detail_json, l.created_at
            FROM admin_audit_log l
            JOIN sys_user u ON u.id = l.admin_user_id
            ORDER BY l.created_at DESC, l.id DESC
            """)
    List<Entry> list(Page<Entry> page);

    enum Action {
        WORD_CHANGE,
        GAME_TOGGLE,
        ROOM_FORCE_DISMISS,
        USER_MUTE,
        USER_BAN,
        USER_UNBAN,
        LEADERBOARD_REFRESH
    }

    record Append(
            long adminUserId,
            Action actionType,
            String targetType,
            String targetId,
            String reason,
            String detailJson
    ) {
    }

    record Entry(
            long id,
            long adminUserId,
            String adminUsername,
            Action actionType,
            String targetType,
            String targetId,
            String reason,
            String detailJson,
            LocalDateTime createdAt
    ) {
    }
}

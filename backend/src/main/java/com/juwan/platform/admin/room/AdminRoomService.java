package com.juwan.platform.admin.room;

import com.juwan.platform.admin.AdminFields;
import com.juwan.platform.admin.audit.AdminAuditLog;
import com.juwan.platform.admin.audit.AdminAuditLogMapper.Action;
import com.juwan.platform.foundation.room.RoomService;
import com.juwan.platform.foundation.room.RoomService.AdminRoom;
import com.juwan.platform.foundation.session.SessionRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 提供所有活跃房间的运行摘要，把管理处置交给房间底座串行处理。 */
@Service
@RequiredArgsConstructor
public class AdminRoomService {

    private final RoomService rooms;
    private final SessionRegistry sessions;
    private final AdminAuditLog audit;

    public Monitor list() {
        List<AdminRoom> active = rooms.activeRooms();
        return new Monitor(
                active,
                active.size(),
                sessions.size()
        );
    }

    public void dismiss(
            long adminId,
            String roomCode,
            UUID roomInstanceId,
            String rawReason
    ) {
        String reason = AdminFields.text(
                rawReason,
                "解散原因",
                255,
                true
        );
        rooms.dismiss(
                roomCode,
                roomInstanceId,
                reason,
                room -> audit.append(
                        adminId,
                        Action.ROOM_FORCE_DISMISS,
                        "ROOM",
                        roomCode,
                        reason,
                        Map.of(
                                "roomInstanceId", room.roomInstanceId(),
                                "gameCode", room.gameCode(),
                                "state", room.state()
                        )
                )
        );
    }

    public record Monitor(
            List<AdminRoom> rooms,
            int roomCount,
            int onlineSessions
    ) {
    }
}

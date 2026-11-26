package com.juwan.platform.admin.catalog;

import com.juwan.platform.admin.AdminFields;
import com.juwan.platform.admin.audit.AdminAuditLog;
import com.juwan.platform.admin.audit.AdminAuditLogMapper.Action;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.foundation.room.GameCatalog.Row;
import com.juwan.platform.foundation.room.GameCatalog.Status;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.mapper.GameCatalogMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/** 管理持久化游戏目录，运行中的对局继续使用它们自己的规则快照。 */
@Service
@RequiredArgsConstructor
public class AdminGameService {

    private final GameCatalogMapper catalog;
    private final AdminAuditLog audit;

    public List<ManagedGame> list() {
        return catalog.list().stream().map(this::view).toList();
    }

    @Transactional
    public ManagedGame update(
            long adminId,
            GameCode code,
            Update input
    ) {
        Row row = catalog.lockGame(code);
        if (row == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "游戏不存在");
        }

        ManagedGame before = view(row);
        if (input.status() != null) {
            row.setStatus(input.status());
        }
        if (input.sortWeight() != null) {
            row.setSortWeight(input.sortWeight());
        }
        if (input.announcement() != null) {
            row.setAnnouncement(AdminFields.text(
                    input.announcement(),
                    "大厅公告",
                    255,
                    false
            ));
        }
        if (input.maintenanceMsg() != null) {
            row.setMaintenanceMsg(AdminFields.text(
                    input.maintenanceMsg(),
                    "维护提示",
                    128,
                    row.getStatus() == Status.MAINTENANCE
            ));
        }

        catalog.updateSettings(row);
        ManagedGame after = view(row);
        audit.append(
                adminId,
                Action.GAME_TOGGLE,
                "GAME",
                code,
                "",
                Map.of("before", before, "after", after)
        );
        return after;
    }

    private ManagedGame view(Row row) {
        return new ManagedGame(
                row.getGameCode(),
                row.getGameName(),
                row.getStatus(),
                row.getSortWeight(),
                row.getAnnouncement(),
                row.getMaintenanceMsg()
        );
    }

    public record Update(
            Integer sortWeight,
            String announcement,
            Status status,
            String maintenanceMsg
    ) {
    }

    public record ManagedGame(
            GameCode gameCode,
            String gameName,
            Status status,
            int sortWeight,
            String announcement,
            String maintenanceMsg
    ) {
    }
}

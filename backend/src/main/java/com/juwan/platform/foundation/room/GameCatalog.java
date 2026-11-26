package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.foundation.room.mapper.GameCatalogMapper;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;

/** 读取持久化目录和规则默认值，房间开局前可独立重新核对维护状态。 */
@Service
@RequiredArgsConstructor
public class GameCatalog {

    private final GameCatalogMapper mapper;
    private final ObjectMapper json;

    public List<Game> list() {
        return mapper.list().stream().map(this::toGame).toList();
    }

    public Game requireOpen(GameCode code) {
        if (code == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择游戏");
        }
        Row row = mapper.find(code);
        if (row == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "游戏不存在");
        }
        if (row.getStatus() != Status.OPEN) {
            throw new BizException(ErrorCode.GAME_UNDER_MAINTENANCE, row.getMaintenanceMsg());
        }
        return toGame(row);
    }

    private Game toGame(Row row) {
        try {
            return new Game(
                    row.getGameCode(),
                    row.getGameName(),
                    row.getMinPlayers(),
                    row.getMaxPlayers(),
                    row.getStatus(),
                    json.readTree(row.getDefaultConfigJson()),
                    row.getAnnouncement(),
                    row.getMaintenanceMsg()
            );
        } catch (IOException exception) {
            throw new IllegalStateException("目录默认规则解析失败，游戏=" + row.getGameCode());
        }
    }

    /** 大厅只读游戏资料。 */
    public record Game(
            GameCode gameCode,
            String gameName,
            int minPlayers,
            int maxPlayers,
            Status status,
            JsonNode defaultConfig,
            String announcement,
            String maintenanceMsg
    ) {
    }

    /** 可建房与开局的目录状态。 */
    public enum Status {
        OPEN,
        MAINTENANCE
    }

    /** 只在目录的数据库映射内使用。 */
    @Getter
    @Setter
    public static class Row {
        private GameCode gameCode;
        private String gameName;
        private int minPlayers;
        private int maxPlayers;
        private int sortWeight;
        private Status status;
        private String defaultConfigJson;
        private String announcement;
        private String maintenanceMsg;
    }
}

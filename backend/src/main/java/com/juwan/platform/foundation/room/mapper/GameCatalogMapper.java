package com.juwan.platform.foundation.room.mapper;

import com.juwan.platform.foundation.room.GameCatalog;
import com.juwan.platform.foundation.room.GameCode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 提供大厅目录、开局复核和管理端配置写入。 */
@Mapper
public interface GameCatalogMapper {

    String COLUMNS = """
            SELECT game_code, game_name, min_players, max_players, status,
                   default_config_json, announcement, maintenance_msg, sort_weight
            FROM game_catalog
            """;

    @Select(COLUMNS + " ORDER BY sort_weight DESC, game_code")
    List<GameCatalog.Row> list();

    @Select(COLUMNS + " WHERE game_code = #{code}")
    GameCatalog.Row find(GameCode code);

    @Select(COLUMNS + " WHERE game_code = #{code} FOR UPDATE")
    GameCatalog.Row lockGame(GameCode code);

    @Update("""
            UPDATE game_catalog SET status = #{status}, sort_weight = #{sortWeight},
              announcement = #{announcement}, maintenance_msg = #{maintenanceMsg}
            WHERE game_code = #{gameCode}
            """)
    void updateSettings(GameCatalog.Row row);
}

package com.juwan.platform.foundation.room.mapper;

import com.juwan.platform.foundation.room.GameCatalog;
import com.juwan.platform.foundation.room.GameCode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 提供大厅目录与开局复核所需的只读查询。 */
@Mapper
public interface GameCatalogMapper {

    String COLUMNS = """
            SELECT game_code, game_name, min_players, max_players, status,
                   default_config_json, announcement, maintenance_msg
            FROM game_catalog
            """;

    @Select(COLUMNS + " ORDER BY sort_weight DESC, game_code")
    List<GameCatalog.Row> list();

    @Select(COLUMNS + " WHERE game_code = #{code}")
    GameCatalog.Row find(GameCode code);
}

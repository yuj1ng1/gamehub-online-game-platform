package com.juwan.platform.foundation.room.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 仅在分配当日房间首个对局号时读取历史序号，避免重启后撞号。 */
@Mapper
public interface MatchSequenceMapper {

    @Select("""
            SELECT COALESCE(MAX(CAST(SUBSTRING_INDEX(match_no, '_', -1) AS UNSIGNED)), 0)
            FROM match_record
            WHERE room_code = #{roomCode} AND match_no LIKE #{pattern} ESCAPE '!'
            """)
    long lastSequence(@Param("roomCode") String roomCode, @Param("pattern") String matchPattern);
}

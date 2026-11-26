package com.juwan.platform.social.friend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.juwan.platform.social.friend.UserFriendship;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 按生成列的唯一索引查找关系，邀约操作可持有该行的共享锁。 */
@Mapper
public interface UserFriendshipMapper extends BaseMapper<UserFriendship> {

    String PAIR = """
            SELECT id, requester_id, addressee_id, status, updated_at
            FROM user_friendship
            WHERE pair_min_id = LEAST(#{first}, #{second})
              AND pair_max_id = GREATEST(#{first}, #{second})
            """;

    @Select(PAIR)
    UserFriendship pair(@Param("first") long first, @Param("second") long second);

    @Select(PAIR + " FOR SHARE")
    UserFriendship sharePair(@Param("first") long first, @Param("second") long second);
}

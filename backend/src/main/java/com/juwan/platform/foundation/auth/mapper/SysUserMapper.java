package com.juwan.platform.foundation.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.juwan.platform.foundation.auth.SysUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 提供账号查询、注册和受控字段更新。 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {

    @Select("""
            SELECT id, role, nickname, avatar_code, status, mute_until, ban_until, ban_reason
            FROM sys_user WHERE id = #{userId} FOR UPDATE
            """)
    SysUser lockAccount(long userId);
}

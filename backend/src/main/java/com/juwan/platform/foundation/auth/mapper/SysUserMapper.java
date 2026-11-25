package com.juwan.platform.foundation.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.juwan.platform.foundation.auth.SysUser;
import org.apache.ibatis.annotations.Mapper;

/** 提供账号查询、注册和受控字段更新。 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {
}

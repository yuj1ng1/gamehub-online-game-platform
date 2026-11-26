package com.juwan.platform.admin.word.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.juwan.platform.admin.word.WordUndercoverPair;
import org.apache.ibatis.annotations.Mapper;

/** 从 MySQL 读取启用的卧底词对。 */
@Mapper
public interface WordUndercoverPairMapper extends BaseMapper<WordUndercoverPair> {
}

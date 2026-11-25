package com.juwan.platform.admin.word.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.juwan.platform.admin.word.WordDrawGuess;
import org.apache.ibatis.annotations.Mapper;

/** 在游戏引擎域之外读取画猜词表。 */
@Mapper
public interface WordDrawGuessMapper extends BaseMapper<WordDrawGuess> {
}

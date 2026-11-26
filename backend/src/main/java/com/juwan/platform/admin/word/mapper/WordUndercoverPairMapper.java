package com.juwan.platform.admin.word.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.juwan.platform.admin.word.WordUndercoverPair;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 管理卧底词对，词项相等性使用生成列相同的数据库排序规则。 */
@Mapper
public interface WordUndercoverPairMapper extends BaseMapper<WordUndercoverPair> {

    @Select("""
            SELECT CONVERT(#{first} USING utf8mb4) COLLATE utf8mb4_0900_ai_ci
                 = CONVERT(#{second} USING utf8mb4) COLLATE utf8mb4_0900_ai_ci
            """)
    boolean equivalent(@Param("first") String first, @Param("second") String second);
}

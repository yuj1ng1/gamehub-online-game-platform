package com.juwan.platform.admin.word;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 对应数据库卧底词对表，正反词对唯一性由生成列约束维护。 */
@Getter
@Setter
@TableName("word_undercover_pair")
public class WordUndercoverPair {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String wordA;
    private String wordB;
    private String category;
    private boolean enabled;
}

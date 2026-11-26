package com.juwan.platform.admin.word;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 对应数据库卧底词对表，正反词对唯一性由生成列约束维护。 */
@Getter
@Setter
@TableName("word_undercover_pair")
public class WordUndercoverPair {

    private Long id;
    private String wordA;
    private String wordB;
    private String category;
    private boolean enabled;
}

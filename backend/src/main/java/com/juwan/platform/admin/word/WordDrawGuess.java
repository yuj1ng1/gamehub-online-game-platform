package com.juwan.platform.admin.word;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 画猜词条持久化映射，字数由管理服务校验和计算。 */
@Getter
@Setter
@TableName("word_draw_guess")
public class WordDrawGuess {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String wordText;
    private int wordLength;
    private String category;
    private boolean enabled;
}

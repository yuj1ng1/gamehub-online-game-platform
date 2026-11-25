package com.juwan.platform.admin.word;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 画猜词库的持久化映射，仅供数据快照层读取。 */
@Getter
@Setter
@TableName("word_draw_guess")
public class WordDrawGuess {

    private Long id;
    private String wordText;
    private int wordLength;
    private String category;
    private boolean enabled;
}

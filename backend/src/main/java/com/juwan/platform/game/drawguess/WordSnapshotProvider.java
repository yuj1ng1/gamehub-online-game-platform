package com.juwan.platform.game.drawguess;

import java.util.List;

/** 为引擎提供可安全冻结到对局中的启用词库快照。 */
public interface WordSnapshotProvider {

    List<Word> drawGuessEnabled();

    /** 单条词语与分类随快照冻结。 */
    record Word(
            String text,
            int length,
            String category
    ) {
    }
}

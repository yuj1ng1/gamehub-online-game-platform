package com.juwan.platform.game.undercover;

import java.util.List;

/** 卧底引擎的词库只读边界，返回当前启用的不可变词对列表。 */
public interface WordSnapshotProvider {

    List<WordPair> undercoverEnabled();

    record WordPair(String wordA, String wordB) {
    }
}

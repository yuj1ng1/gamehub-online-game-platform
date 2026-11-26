package com.juwan.platform.admin.word;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.juwan.platform.admin.word.mapper.WordDrawGuessMapper;
import com.juwan.platform.game.drawguess.WordSnapshotProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/** 定期替换不可变启用词快照，开局与抽词只读取内存。 */
@Component
@RequiredArgsConstructor
@Slf4j
public final class DrawGuessWordSnapshot implements WordSnapshotProvider, ApplicationRunner {

    private final WordDrawGuessMapper mapper;
    private volatile List<Word> enabled = List.of();

    @Override
    public void run(ApplicationArguments args) {
        refresh();
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    void refreshPeriodically() {
        try {
            refresh();
        } catch (DataAccessException exception) {
            // 刷新失败时继续使用上次成功读取的词库，避免日志带出词库内容。
            log.warn("画猜词库快照刷新失败，异常类型={}", exception.getClass().getName());
        }
    }

    /** 定时与治理刷新串行读取，避免旧查询晚返回时覆盖新快照。 */
    synchronized void refresh() {
        enabled = mapper.selectList(Wrappers.lambdaQuery(WordDrawGuess.class)
                        .select(
                                WordDrawGuess::getWordText,
                                WordDrawGuess::getWordLength,
                                WordDrawGuess::getCategory
                        )
                        .eq(WordDrawGuess::isEnabled, true))
                .stream()
                .map(row -> new Word(
                        row.getWordText(),
                        row.getWordLength(),
                        row.getCategory()
                ))
                .toList();
    }

    @Override
    public List<Word> drawGuessEnabled() {
        return enabled;
    }
}

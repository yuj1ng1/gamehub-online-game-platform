package com.juwan.platform.admin.word;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.juwan.platform.admin.word.mapper.WordUndercoverPairMapper;
import com.juwan.platform.game.undercover.WordSnapshotProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/** 启动及定时刷新卧底词对，开局读取不可变列表时无需访问数据库。 */
@Component
@RequiredArgsConstructor
@Slf4j
public final class UndercoverWordSnapshot implements WordSnapshotProvider, ApplicationRunner {

    private final WordUndercoverPairMapper mapper;
    private volatile List<WordPair> enabled = List.of();

    @Override
    public void run(ApplicationArguments args) {
        refresh();
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    void refreshPeriodically() {
        try {
            refresh();
        } catch (DataAccessException exception) {
            // 失败时保留上次成功的快照，日志只保留异常类型。
            log.warn("卧底词对快照刷新失败，异常类型={}", exception.getClass().getName());
        }
    }

    /** 定时与治理刷新串行读取，避免旧查询晚返回时覆盖新快照。 */
    synchronized void refresh() {
        enabled = mapper.selectList(Wrappers.lambdaQuery(WordUndercoverPair.class)
                        .select(WordUndercoverPair::getWordA, WordUndercoverPair::getWordB)
                        .eq(WordUndercoverPair::isEnabled, true))
                .stream()
                .filter(row -> !row.getWordA().isBlank() && !row.getWordB().isBlank())
                .map(row -> new WordPair(row.getWordA(), row.getWordB()))
                .toList();
    }

    @Override
    public List<WordPair> undercoverEnabled() {
        return enabled;
    }
}

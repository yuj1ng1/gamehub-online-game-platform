package com.juwan.platform.social.stats;

import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.social.stats.mapper.GameStatsMapper;
import com.juwan.platform.social.stats.mapper.LeaderboardMapper;
import com.juwan.platform.social.stats.mapper.LeaderboardMapper.RankRow;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LeaderboardCacheTest {

    @Test
    void 失效过程中旧查询不能回填且其他游戏缓存继续可用() throws Exception {
        LeaderboardMapper mapper = mock(LeaderboardMapper.class);
        LeaderboardService service = new LeaderboardService(
                Clock.systemUTC(),
                mapper,
                mock(GameStatsMapper.class)
        );
        ActorPrincipal guest = new ActorPrincipal(
                "G_TEST",
                null,
                Role.GUEST,
                "fixture",
                Long.MAX_VALUE,
                "测试游客",
                "avatar_01",
                null
        );
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        RankRow fresh = new RankRow(
                1,
                1,
                "新成绩",
                "avatar_01",
                3,
                1,
                22
        );

        when(mapper.top(BoardType.DRAW_GUESS)).thenAnswer(call -> {
            reading.countDown();
            assertThat(resume.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of();
        }).thenReturn(List.of(fresh));
        when(mapper.top(BoardType.GOMOKU)).thenReturn(List.of());
        service.board(BoardType.GOMOKU, guest);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> service.board(BoardType.DRAW_GUESS, guest));
            try {
                assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue();
                service.invalidate(GameCode.DRAW_GUESS);
            } finally {
                resume.countDown();
            }
            assertThat(result.get(5, TimeUnit.SECONDS)).containsEntry("entries", List.of(fresh));
        }
        assertThat(service.board(BoardType.DRAW_GUESS, guest)).containsEntry("entries", List.of(fresh));
        service.board(BoardType.GOMOKU, guest);
        verify(mapper, times(2)).top(BoardType.DRAW_GUESS);
        verify(mapper).top(BoardType.GOMOKU);
    }
}

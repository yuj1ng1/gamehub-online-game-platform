package com.juwan.platform.game.undercover;

import com.fasterxml.jackson.databind.node.MissingNode;
import com.juwan.platform.game.undercover.UndercoverMatcher.Fixture;
import com.juwan.platform.game.undercover.WordSnapshotProvider.WordPair;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 通过可控随机源验证无互换夹具时的发词分配。 */
class UndercoverMatcherTest {

    @ParameterizedTest
    @CsvSource({"false,雪松,银杏", "true,银杏,雪松"})
    void 未指定互换时按随机布尔值分配词对(
            boolean swap,
            String expectedCivilianWord,
            String expectedUndercoverWord
    ) {
        List<Integer> seats = List.of(0, 1, 2);
        Fixture fixture = Fixture.read(
                MissingNode.getInstance(),
                seats,
                1,
                false
        );
        assertThat(fixture.swapWords()).isNull();
        RandomGenerator random = mock(RandomGenerator.class);
        when(random.nextBoolean()).thenReturn(swap);

        var deal = UndercoverMatcher.deal(
                seats,
                1,
                false,
                List.of(new WordPair("雪松", "银杏")),
                fixture,
                random
        );

        verify(random).nextBoolean();
        assertThat(deal.civilianWord()).isEqualTo(expectedCivilianWord);
        assertThat(deal.undercoverWord()).isEqualTo(expectedUndercoverWord);
    }
}

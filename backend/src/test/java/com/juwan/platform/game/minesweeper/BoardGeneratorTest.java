package com.juwan.platform.game.minesweeper;

import com.fasterxml.jackson.databind.node.MissingNode;
import com.juwan.platform.game.minesweeper.BoardGenerator.Difficulty;
import com.juwan.platform.game.minesweeper.BoardGenerator.Options;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

/** 检查两档雷图的确定性、雷数与内部九宫格安全边界。 */
class BoardGeneratorTest {

    @ParameterizedTest
    @EnumSource(Difficulty.class)
    void 相同种子产生同一张雷图且起手区无雷(Difficulty difficulty) {
        Options options = Options.read(MissingNode.getInstance(), difficulty);
        var first = BoardGenerator.generate(
                difficulty,
                options,
                9988L
        );
        var second = BoardGenerator.generate(
                difficulty,
                options,
                9988L
        );
        assertThat(first.start).isEqualTo(second.start);
        assertThat(first.start.x()).isBetween(1, difficulty.size - 2);
        assertThat(first.start.y()).isBetween(1, difficulty.size - 2);

        int mines = 0;
        for (int y = 0; y < difficulty.size; y++) {
            for (int x = 0; x < difficulty.size; x++) {
                int index = first.index(x, y);
                int value = first.value(index);
                assertThat(value).isEqualTo(second.value(index));
                if (value < 0) {
                    mines++;
                }
                if (Math.abs(x - first.start.x()) <= 1 && Math.abs(y - first.start.y()) <= 1) {
                    assertThat(value).isNotNegative();
                }
            }
        }
        assertThat(mines).isEqualTo(difficulty.mineCount);
        assertThat(first.value(first.index(first.start.x(), first.start.y()))).isZero();
    }
}

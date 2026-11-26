package com.juwan.platform.game.minesweeper;

import com.fasterxml.jackson.databind.JsonNode;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;

/** 生成局内共享的只读雷图，只有引擎可以读取雷的位置。 */
final class BoardGenerator {

    private BoardGenerator() {
    }

    static Board generate(
            Difficulty difficulty,
            Options options,
            long seed
    ) {
        Random random = new Random(seed);
        int size = difficulty.size;
        Point start = options.start() != null ? options.start() : new Point(
                1 + random.nextInt(size - 2),
                1 + random.nextInt(size - 2)
        );
        int[] values = new int[size * size];
        if (options.mines().isEmpty()) {
            List<Integer> candidates = new ArrayList<>();
            for (int index = 0; index < values.length; index++) {
                if (outsideStart(
                        index % size,
                        index / size,
                        start
                )) {
                    candidates.add(index);
                }
            }
            Collections.shuffle(candidates, random);
            for (int index : candidates.subList(0, difficulty.mineCount)) {
                values[index] = -1;
            }
        } else {
            for (Point mine : options.mines()) {
                values[mine.y() * size + mine.x()] = -1;
            }
        }

        List<List<Integer>> neighbors = new ArrayList<>(values.length);
        for (int index = 0; index < values.length; index++) {
            neighbors.add(neighborsOf(index, size));
            if (values[index] >= 0) {
                values[index] = (int) neighbors.get(index).stream().filter(cell -> values[cell] < 0).count();
            }
        }
        return new Board(
                difficulty,
                start,
                values,
                List.copyOf(neighbors)
        );
    }

    private static List<Integer> neighborsOf(int index, int size) {
        List<Integer> result = new ArrayList<>(8);
        int x = index % size;
        int y = index / size;
        for (int ny = Math.max(0, y - 1); ny <= Math.min(size - 1, y + 1); ny++) {
            for (int nx = Math.max(0, x - 1); nx <= Math.min(size - 1, x + 1); nx++) {
                int adjacent = ny * size + nx;
                if (adjacent != index) {
                    result.add(adjacent);
                }
            }
        }
        return List.copyOf(result);
    }

    private static boolean outsideStart(
            int x,
            int y,
            Point start
    ) {
        return Math.abs(x - start.x()) > 1 || Math.abs(y - start.y()) > 1;
    }

    enum Difficulty {
        BEGINNER(
                9,
                10,
                180_000
        ),
        INTERMEDIATE(
                16,
                40,
                360_000
        );

        final int size;
        final int mineCount;
        final int timeLimitMs;

        Difficulty(
                int size,
                int mineCount,
                int timeLimitMs
        ) {
            this.size = size;
            this.mineCount = mineCount;
            this.timeLimitMs = timeLimitMs;
        }

        int safeCount() {
            return size * size - mineCount;
        }
    }

    record Point(int x, int y) {
    }

    /** 由已受控的房间配置解析固定雷图，强制保留起手区域。 */
    record Options(
            Long seed,
            Point start,
            List<Point> mines
    ) {

        static Options read(JsonNode fixture, Difficulty difficulty) {
            JsonNode rawSeed = fixture.path("seed");
            if (!rawSeed.isMissingNode() && (!rawSeed.isIntegralNumber() || !rawSeed.canConvertToLong())) {
                throw invalid("seed 必须是 64 位整数");
            }
            Point start = null;
            if (fixture.has("startX") || fixture.has("startY")) {
                start = new Point(
                        coordinate(
                                fixture.path("startX"),
                                1,
                                difficulty.size - 2
                        ),
                        coordinate(
                                fixture.path("startY"),
                                1,
                                difficulty.size - 2
                        )
                );
            }

            JsonNode rawMines = fixture.path("mines");
            List<Point> mines = rawMines.isMissingNode() ? List.of() : readMines(
                    rawMines,
                    difficulty,
                    start
            );
            return new Options(
                    rawSeed.isMissingNode() ? null : rawSeed.longValue(),
                    start,
                    mines
            );
        }

        private static List<Point> readMines(
                JsonNode rawMines,
                Difficulty difficulty,
                Point start
        ) {
            if (start == null || !rawMines.isArray() || rawMines.size() != difficulty.mineCount) {
                throw invalid("固定雷图须指定起手格，并与当前难度雷数一致");
            }
            var mines = new LinkedHashSet<Point>();
            for (JsonNode entry : rawMines) {
                if (!entry.isArray() || entry.size() != 2) {
                    throw invalid("固定雷图的每个坐标须为 [x, y]");
                }
                int x = coordinate(
                        entry.get(0),
                        0,
                        difficulty.size - 1
                );
                int y = coordinate(
                        entry.get(1),
                        0,
                        difficulty.size - 1
                );
                if (!outsideStart(
                        x,
                        y,
                        start
                ) || !mines.add(new Point(x, y))) {
                    throw invalid("地雷不得重叠或进入起手九宫格");
                }
            }
            return List.copyOf(mines);
        }

        private static int coordinate(
                JsonNode node,
                int min,
                int max
        ) {
            if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < min || node.intValue() > max) {
                throw invalid("固定雷图坐标不合法");
            }
            return node.intValue();
        }

        private static BizException invalid(String detail) {
            return new BizException(ErrorCode.PARAM_INVALID, detail);
        }
    }

    /** 共享雷图生成后不再修改，个人操作只改变各自盘面。 */
    static final class Board {

        final Difficulty difficulty;
        final Point start;
        private final int[] values;
        private final List<List<Integer>> neighbors;

        private Board(
                Difficulty difficulty,
                Point start,
                int[] values,
                List<List<Integer>> neighbors
        ) {
            this.difficulty = difficulty;
            this.start = start;
            this.values = values;
            this.neighbors = neighbors;
        }

        int index(int x, int y) {
            if (x < 0 || x >= difficulty.size || y < 0 || y >= difficulty.size) {
                throw new BizException(ErrorCode.PARAM_INVALID, "坐标超出雷区");
            }
            return y * difficulty.size + x;
        }

        int value(int index) {
            return values[index];
        }

        List<Integer> neighbors(int index) {
            return neighbors.get(index);
        }
    }
}

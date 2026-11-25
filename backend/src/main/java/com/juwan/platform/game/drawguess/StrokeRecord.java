package com.juwan.platform.game.drawguess;

import java.util.ArrayList;
import java.util.List;

/** 小回合中仍可见的一笔，只在房间锁内追加已校验的坐标。 */
final class StrokeRecord {

    static final int POINT_SCALE = 1000;
    static final int POINT_STRIDE = POINT_SCALE + 1;

    final int id;
    final Brush brush;
    final List<Integer> points = new ArrayList<>();

    StrokeRecord(int id, Brush brush) {
        this.id = id;
        this.brush = brush;
    }

    /** 以整数元组保存全量笔迹，8000 笔各一点时也能装进单会话出站队列。 */
    int[] compact() {
        int[] record = new int[2 + points.size()];
        record[0] = id;
        record[1] = brush.compact();
        for (int index = 0; index < points.size(); index++) {
            record[index + 2] = points.get(index);
        }
        return record;
    }

    enum Tool {
        PEN,
        ERASER
    }

    enum Width {
        XS(0.003),
        S(0.006),
        M(0.011),
        L(0.020),
        XL(0.034);

        final double ratio;

        Width(double ratio) {
            this.ratio = ratio;
        }
    }

    /** 已按工具规则归一的颜色与线宽，后续分批追加必须使用相同样式。 */
    record Brush(
            Tool tool,
            Width width,
            String color
    ) {
        int compact() {
            int rgb = Integer.parseInt(color.substring(1), 16);
            return rgb * 10 + tool.ordinal() * 5 + width.ordinal();
        }
    }
}

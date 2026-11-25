package com.juwan.platform.game.drawguess;

import com.fasterxml.jackson.databind.JsonNode;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.game.drawguess.StrokeRecord.Brush;
import com.juwan.platform.game.drawguess.StrokeRecord.Tool;
import com.juwan.platform.game.drawguess.StrokeRecord.Width;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 在房间锁内维护画板可见笔迹与单调点数预算。 */
final class DrawGuessCanvas {

    static final int POINT_LIMIT = 8000;
    private static final int MAX_STROKE_ID = 999_999;
    private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    private final Deque<StrokeRecord> strokes = new ArrayDeque<>();

    int totalReceivedPoints;
    int lastStrokeId;

    StrokeAppend append(JsonNode input) {
        JsonNode id = input.path("strokeId");
        JsonNode points = input.path("points");
        if (!id.isIntegralNumber() || !id.canConvertToInt() || id.intValue() < 1 || id.intValue() > MAX_STROKE_ID) {
            throw denied("笔迹编号不合法");
        }
        if (!points.isArray() || points.isEmpty()) {
            throw denied("笔迹坐标不能为空");
        }
        if (points.size() > POINT_LIMIT - totalReceivedPoints) {
            throw denied("本回合画板已达 8000 点上限");
        }

        int strokeId = id.intValue();
        StrokeRecord tail = strokes.peekLast();
        Brush brush = brush(input);
        boolean newStroke = strokeId > lastStrokeId;
        if (!newStroke && (strokeId != lastStrokeId || tail == null || tail.id != strokeId
                || !tail.brush.equals(brush))) {
            throw denied("该笔迹已结束或画笔设置已更改");
        }

        int[] packed = new int[points.size()];
        double[][] normalized = new double[points.size()][2];
        for (int index = 0; index < points.size(); index++) {
            JsonNode point = points.get(index);
            if (!point.isArray() || point.size() != 2) {
                throw denied("笔迹坐标须包含横纵两个值");
            }
            int x = coordinate(point.get(0));
            int y = coordinate(point.get(1));
            packed[index] = x * StrokeRecord.POINT_STRIDE + y;
            normalized[index][0] = (double) x / StrokeRecord.POINT_SCALE;
            normalized[index][1] = (double) y / StrokeRecord.POINT_SCALE;
        }

        if (newStroke) {
            tail = new StrokeRecord(strokeId, brush);
            strokes.addLast(tail);
            lastStrokeId = strokeId;
        }
        for (int point : packed) {
            tail.points.add(point);
        }
        totalReceivedPoints += packed.length;
        return new StrokeAppend(
                "DRAW_STROKE_APPEND",
                strokeId,
                brush.tool(),
                brush.width(),
                brush.width().ratio,
                brush.color(),
                normalized,
                totalReceivedPoints
        );
    }

    int undo() {
        if (strokes.isEmpty()) {
            throw denied("没有可撤销的笔迹");
        }
        // 点数和笔迹编号保留，撤销后的延迟批次不能重新画出同一笔。
        return strokes.removeLast().id;
    }

    void clear() {
        // 清屏只改变可见笔迹，8000 点预算按整个小回合累计。
        strokes.clear();
    }

    List<int[]> snapshot() {
        return strokes.stream().map(StrokeRecord::compact).toList();
    }

    private Brush brush(JsonNode input) {
        String requestedTool = input.path("tool").isMissingNode() ? "PEN" : input.path("tool").textValue();
        String requestedWidth = input.path("widthLevel").isMissingNode() ? "M" : input.path("widthLevel").textValue();
        if (requestedTool == null || requestedWidth == null) {
            throw denied("画笔或线宽不合法");
        }

        Tool tool;
        Width width;
        try {
            tool = Tool.valueOf(requestedTool);
            width = Width.valueOf(requestedWidth);
        } catch (IllegalArgumentException exception) {
            throw denied("画笔或线宽不合法");
        }
        String color = input.path("color").isMissingNode() ? "#000000" : input.path("color").textValue();
        if (tool == Tool.ERASER) {
            color = "#FFFFFF";
        }
        if (color == null || !HEX_COLOR.matcher(color).matches()) {
            throw denied("颜色须使用六位十六进制值");
        }
        return new Brush(
                tool,
                width,
                color.toUpperCase(Locale.ROOT)
        );
    }

    private int coordinate(JsonNode value) {
        double number = value.doubleValue();
        if (!value.isNumber() || !Double.isFinite(number) || number < 0 || number > 1) {
            throw denied("笔迹坐标必须在 0 到 1 之间");
        }
        return (int) Math.round(number * StrokeRecord.POINT_SCALE);
    }

    private BizException denied(String message) {
        return new BizException(ErrorCode.GAME_ACTION_DENIED, message);
    }

    /** 增量事件保持规范坐标与可直接渲染的画笔属性。 */
    record StrokeAppend(
            String eventType,
            int strokeId,
            Tool tool,
            Width widthLevel,
            double widthRatio,
            String color,
            double[][] points,
            int totalReceivedPoints
    ) {
    }
}

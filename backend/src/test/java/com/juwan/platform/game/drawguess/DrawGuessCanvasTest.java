package com.juwan.platform.game.drawguess;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DrawGuessCanvasTest {

    @Test
    void 八千个独立单点笔迹的重连数据留有出站缓冲余量() throws Exception {
        var json = new ObjectMapper();
        var canvas = new DrawGuessCanvas();
        var stroke = json.createObjectNode()
                .put("tool", "ERASER")
                .put("color", "#121212")
                .put("widthLevel", "XL");
        stroke.putArray("points").addArray().add(1).add(1);
        for (int index = 0; index < 8000; index++) {
            canvas.append(stroke.put("strokeId", 992_000 + index));
        }

        var restored = canvas.snapshot();
        assertThat(restored).hasSize(8000);
        assertThat(restored.getLast()).containsExactly(999_999, 167_772_159, 1_002_000);
        assertThat(json.writeValueAsBytes(restored).length).isLessThan(220 * 1024);
    }
}

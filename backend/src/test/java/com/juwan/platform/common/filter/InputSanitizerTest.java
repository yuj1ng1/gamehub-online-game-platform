package com.juwan.platform.common.filter;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InputSanitizerTest {

    @Test
    void removesAsciiControlsAndPreservesPlainText() {
        String input = " \u0000<em>测试文本</em>\t 🤝\u007f\r\n第二行\u001f ";

        assertThat(InputSanitizer.sanitize(input)).isEqualTo("<em>测试文本</em> 🤝\n第二行");
    }

    @Test
    void distinguishesMissingAndEmptyFields() {
        assertThat(InputSanitizer.sanitize(null)).isNull();
        assertThat(InputSanitizer.sanitize("\t \u0000 \r\n")).isEmpty();
    }
}

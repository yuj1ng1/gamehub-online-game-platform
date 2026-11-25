package com.juwan.platform.common.util;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CodeGeneratorTest {

    @Test
    void producesPlatformIdentifierFormats() {
        assertThat(CodeGenerator.guestActorId()).matches("G_[a-f0-9]{12}");
        assertThat(CodeGenerator.tokenId()).matches("tk_[a-f0-9]{32}");
        assertThat(CodeGenerator.roomCode()).matches("[1-9][0-9]{5}");
    }

    @Test
    void usesShanghaiCalendarDayForMatchNumber() {
        String matchNo = CodeGenerator.matchNo(
                "384920",
                12,
                Instant.parse("2026-11-24T16:00:00Z")
        );

        assertThat(matchNo).isEqualTo("M20261125_384920_0012");
    }

    @Test
    void rejectsOutOfRangeRoomCode() {
        Instant now = Instant.parse("2026-11-25T00:00:00Z");
        BizException exception = assertThrows(
                BizException.class,
                () -> CodeGenerator.matchNo(
                        "038492",
                        1,
                        now
                )
        );

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
    }
}

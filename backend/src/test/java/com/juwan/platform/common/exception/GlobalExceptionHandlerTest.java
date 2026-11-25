package com.juwan.platform.common.exception;

import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.common.api.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ContractController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void serializesTheSuccessEnvelopeWithNullData() throws Exception {
        mvc.perform(get("/contract/ok"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("OK"))
                .andExpect(jsonPath("$.data").value(nullValue()))
                .andExpect(jsonPath("$.timestamp").isNumber());
    }

    @Test
    void preservesBusinessStatusAndSafeDetails() throws Exception {
        mvc.perform(get("/contract/business"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(4003))
                .andExpect(jsonPath("$.data.canSpectate").value(true));
    }

    @Test
    void mapsUnreadableJsonToParamInvalid() throws Exception {
        mvc.perform(post("/contract/json")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @Test
    void masksInternalErrorDetails() throws Exception {
        mvc.perform(get("/contract/internal"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("服务暂时不可用"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @RestController
    static class ContractController {

        @GetMapping("/contract/ok")
        ApiResponse<Void> ok() {
            return ApiResponse.ok(null);
        }

        @GetMapping("/contract/business")
        ApiResponse<Void> business() {
            throw new BizException(
                    ErrorCode.ROOM_SEAT_FULL,
                    null,
                    Map.of("canSpectate", true)
            );
        }

        @PostMapping("/contract/json")
        ApiResponse<Map<String, String>> parse(@RequestBody Map<String, String> payload) {
            return ApiResponse.ok(payload);
        }

        @GetMapping("/contract/internal")
        ApiResponse<Void> internal() {
            throw new IllegalStateException("内部诊断上下文");
        }
    }
}

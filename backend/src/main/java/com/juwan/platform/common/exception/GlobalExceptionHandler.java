package com.juwan.platform.common.exception;

import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.common.api.ErrorCode;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.Arrays;

/**
 * 为业务拒绝和 MVC 请求异常生成统一信封，保留 HTTP 状态与框架要求的响应头。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Object>> handleBusinessError(BizException exception) {
        ErrorCode error = exception.getErrorCode();
        ApiResponse<Object> response = ApiResponse.of(
                error.code(),
                exception.getMessage(),
                exception.getData()
        );
        return ResponseEntity.status(error.httpStatus()).body(response);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception,
            Object body,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {
        if (status.is5xxServerError()) {
            logUnexpected(exception);
        }

        return super.handleExceptionInternal(
                exception,
                frameworkError(status),
                headers,
                status,
                request
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpectedError(Exception exception) {
        logUnexpected(exception);
        HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
        return ResponseEntity.status(status).body(frameworkError(status));
    }

    private ApiResponse<Void> frameworkError(HttpStatusCode status) {
        if (status.value() == HttpStatus.BAD_REQUEST.value()) {
            return ApiResponse.of(
                    ErrorCode.PARAM_INVALID.code(),
                    ErrorCode.PARAM_INVALID.message(),
                    null
            );
        }

        // MVC 传输层故障沿用 HTTP 状态值，业务错误码仍由第 01 册字典定义。
        String message = status.is5xxServerError() ? "服务暂时不可用" : "无法处理该请求";
        return ApiResponse.of(
                status.value(),
                message,
                null
        );
    }

    private void logUnexpected(Exception exception) {
        // 框架异常消息可能带有请求体、SQL 参数或握手凭证，只保留异常类型和代码位置。
        log.error(
                "请求处理失败，异常类型={}，发生位置={}",
                exception.getClass().getName(),
                Arrays.stream(exception.getStackTrace()).findFirst().orElse(null)
        );
    }
}

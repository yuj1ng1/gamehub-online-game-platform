package com.juwan.platform.common.exception;

import com.juwan.platform.common.api.ErrorCode;

import java.io.Serial;

/**
 * 表示已知的业务拒绝。消息和数据可返回客户端，调用方应先按接口契约脱敏。
 */
public class BizException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final ErrorCode errorCode;
    private final transient Object data;

    public BizException(ErrorCode errorCode) {
        this(errorCode, null);
    }

    public BizException(ErrorCode errorCode, String message) {
        this(
                errorCode,
                message,
                null
        );
    }

    public BizException(
            ErrorCode errorCode,
            String message,
            Object data
    ) {
        super(message == null || message.isBlank() ? errorCode.message() : message);
        this.errorCode = errorCode;
        this.data = data;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public Object getData() {
        return data;
    }
}

package com.juwan.platform.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.juwan.platform.common.util.ClockUtil;

/**
 * REST 统一响应信封，timestamp 使用 Unix 毫秒时间戳，data 字段在无数据时仍保留。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ApiResponse<T>(
        int code,
        String message,
        T data,
        long timestamp
) {

    /**
     * 构造带有服务端时间戳的成功响应。
     *
     * @param data 响应载荷，可为空
     * @return 业务码为零的响应
     */
    public static <T> ApiResponse<T> ok(T data) {
        return of(
                ErrorCode.OK.code(),
                ErrorCode.OK.message(),
                data
        );
    }

    /**
     * 按当前服务端时间封装响应。
     *
     * @param code 响应码
     * @param message 面向客户端的消息
     * @param data 可按接口契约公开的载荷
     * @return 统一信封
     */
    public static <T> ApiResponse<T> of(
            int code,
            String message,
            T data
    ) {
        return new ApiResponse<>(
                code,
                message,
                data,
                ClockUtil.nowMillis()
        );
    }
}

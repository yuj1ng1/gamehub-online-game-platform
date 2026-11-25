package com.juwan.platform.common.api;

import org.springframework.http.HttpStatus;

/**
 * HTTP 与 WebSocket 共用的业务错误码，数值与 HTTP 状态遵循第 01 册。
 */
public enum ErrorCode {

    OK(0, HttpStatus.OK, "OK"),

    PARAM_INVALID(1001, HttpStatus.BAD_REQUEST, "请求参数不合法"),
    SENSITIVE_WORD_BLOCKED(1002, HttpStatus.BAD_REQUEST, "内容含有敏感词"),
    RATE_LIMITED(1003, HttpStatus.TOO_MANY_REQUESTS, "操作过于频繁，请稍后再试"),

    UNAUTHORIZED(2001, HttpStatus.UNAUTHORIZED, "请重新登录"),
    SESSION_KICKED(2002, HttpStatus.UNAUTHORIZED, "账号已在其他设备登录"),
    ACCOUNT_BANNED(2003, HttpStatus.FORBIDDEN, "账号处于封禁期"),
    FORBIDDEN_ROLE(2004, HttpStatus.FORBIDDEN, "当前身份无权执行此操作"),
    USER_MUTED(2005, HttpStatus.FORBIDDEN, "账号处于禁言期"),

    ROOM_CAPACITY_FULL(3001, HttpStatus.SERVICE_UNAVAILABLE, "房间数量已达上限"),
    SESSION_CAPACITY_FULL(3002, HttpStatus.SERVICE_UNAVAILABLE, "当前联机人数已满"),

    ROOM_NOT_FOUND(4001, HttpStatus.NOT_FOUND, "房间不存在或已解散"),
    ROOM_PASSWORD_INVALID(4002, HttpStatus.FORBIDDEN, "房间密码错误"),
    ROOM_SEAT_FULL(4003, HttpStatus.CONFLICT, "房间在座席位已满"),
    ROOM_SPECTATE_DISABLED_OR_FULL(4004, HttpStatus.CONFLICT, "房间无法继续接纳观战者"),
    ALREADY_IN_ANOTHER_ROOM(4005, HttpStatus.CONFLICT, "请先退出当前房间"),
    ROOM_STATE_INVALID(4006, HttpStatus.CONFLICT, "当前房间状态下无法执行此操作"),
    NOT_ROOM_HOST(4007, HttpStatus.FORBIDDEN, "仅房主可以执行此操作"),
    GAME_UNDER_MAINTENANCE(4008, HttpStatus.CONFLICT, "游戏正在维护"),
    WORD_STOCK_INSUFFICIENT(4009, HttpStatus.CONFLICT, "当前可用词库不足"),

    FRIEND_LIMIT_OR_DUPLICATE(5001, HttpStatus.CONFLICT, "好友申请重复、无效或已达到好友上限"),
    INVITE_INVALID_OR_EXPIRED(5002, HttpStatus.GONE, "邀约已失效"),

    GAME_ACTION_DENIED(6001, HttpStatus.BAD_REQUEST, "当前游戏操作不符合规则"),

    ADMIN_CONFLICT(7001, HttpStatus.CONFLICT, "管理操作与现有数据冲突");

    private final int code;
    private final HttpStatus httpStatus;
    private final String message;

    ErrorCode(
            int code,
            HttpStatus httpStatus,
            String message
    ) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public int code() {
        return code;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }

    public String message() {
        return message;
    }
}

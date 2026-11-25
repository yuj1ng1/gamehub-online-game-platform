package com.juwan.platform.foundation.ws;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;

import java.util.Set;

/** 第 04 册 v1 WS 信封，房间外事件的 roomCode 与 seq 可为空。 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record WsEnvelope(
        int v,
        String type,
        String reqId,
        String roomCode,
        Long seq,
        long serverTs,
        int code,
        String msg,
        Object data
) {

    public static final int VERSION = 1;

    public static WsEnvelope event(
            String type,
            String reqId,
            String roomCode,
            Long seq,
            long now,
            Object data
    ) {
        return new WsEnvelope(
                VERSION,
                type,
                reqId,
                roomCode,
                seq,
                now,
                ErrorCode.OK.code(),
                ErrorCode.OK.message(),
                data
        );
    }

    public static WsEnvelope error(
            String reqId,
            long now,
            BizException error
    ) {
        int code = error.getErrorCode().code();
        return new WsEnvelope(
                VERSION,
                "ERROR_ACK",
                reqId,
                null,
                null,
                now,
                code,
                error.getMessage(),
                new ErrorAck(
                        reqId,
                        code,
                        error.getMessage(),
                        error.getData()
                )
        );
    }

    public static String readRequestId(JsonNode root) {
        if (root == null) {
            return null;
        }
        JsonNode id = root.path("reqId");
        return id.isTextual() && id.asText().length() <= 96 && !id.asText().isBlank()
                ? id.asText()
                : null;
    }

    /** 上行指令结构仅接受 v1 和已登记类型，业务字段由对应入口校验。 */
    public record Inbound(
            String type,
            String reqId,
            JsonNode data
    ) {

        private static final Set<String> TYPES = Set.of(
                "PING",
                "ROOM_SYNC",
                "ROOM_READY_SET",
                "ROOM_UPDATE_RULES",
                "ROOM_START_GAME",
                "ROOM_RETURN_WAITING",
                "ROOM_LEAVE",
                "CHAT_SEND",
                "GAME_CMD"
        );

        public static Inbound read(JsonNode root) {
            if (root == null || !root.isObject()) {
                throw new BizException(ErrorCode.PARAM_INVALID);
            }

            JsonNode version = root.path("v");
            JsonNode ts = root.path("ts");
            String type = root.path("type").asText("");
            String reqId = readRequestId(root);
            JsonNode data = root.path("data");
            if (!version.isIntegralNumber()
                    || !version.canConvertToInt()
                    || version.intValue() != VERSION
                    || !ts.isIntegralNumber()
                    || !ts.canConvertToLong()
                    || ts.longValue() < 0
                    || reqId == null
                    || !TYPES.contains(type)
                    || !data.isObject()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "WebSocket 指令信封不合法");
            }

            return new Inbound(
                    type,
                    reqId,
                    data
            );
        }
    }

    private record ErrorAck(
            String reqId,
            int code,
            String msg,
            Object detail
    ) {
    }
}

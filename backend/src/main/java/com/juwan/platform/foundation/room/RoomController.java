package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.common.filter.ClientAddress;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import com.juwan.platform.foundation.session.SessionRegistry;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 房间与大厅 REST 入口，成员归属由同一身份代次和房间服务裁定。 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class RoomController {

    private final GameCatalog catalog;
    private final RoomService rooms;
    private final SessionRegistry sessions;
    private final ClientAddress clientAddress;

    @GetMapping("/games")
    public ApiResponse<List<GameCatalog.Game>> games() {
        return ApiResponse.ok(catalog.list());
    }

    @GetMapping("/rooms")
    public ApiResponse<List<RoomService.Summary>> list(
            @RequestParam(required = false) GameCode gameCode,
            @RequestParam(required = false) RoomState state
    ) {
        return ApiResponse.ok(rooms.list(gameCode, state));
    }

    @PostMapping("/rooms")
    public ApiResponse<RoomService.Admission> create(
            @RequestBody JsonNode input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(sessions.withRoomAdmission(
                TokenAuthInterceptor.principal(request),
                entry -> rooms.create(entry, input)
        ));
    }

    @PostMapping("/rooms/{roomCode}/join")
    public ApiResponse<RoomService.Admission> join(
            @PathVariable String roomCode,
            @RequestBody(required = false) PasswordInput input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(sessions.withRoomAdmission(
                TokenAuthInterceptor.principal(request),
                entry -> rooms.join(
                        entry,
                        roomCode,
                        input == null ? null : input.password(),
                        clientAddress.resolve(request),
                        false
                )
        ));
    }

    @PostMapping("/rooms/{roomCode}/spectate")
    public ApiResponse<RoomService.Admission> spectate(
            @PathVariable String roomCode,
            @RequestBody(required = false) PasswordInput input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(sessions.withRoomAdmission(
                TokenAuthInterceptor.principal(request),
                entry -> rooms.join(
                        entry,
                        roomCode,
                        input == null ? null : input.password(),
                        clientAddress.resolve(request),
                        true
                )
        ));
    }

    @GetMapping("/rooms/current")
    public ApiResponse<RoomService.Current> current(HttpServletRequest request) {
        return ApiResponse.ok(sessions.withActive(
                TokenAuthInterceptor.principal(request),
                rooms::current
        ));
    }

    /** 私有房入座与旁观共用密码请求。 */
    public record PasswordInput(String password) {
    }
}

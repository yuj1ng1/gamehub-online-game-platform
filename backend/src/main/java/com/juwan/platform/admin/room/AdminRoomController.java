package com.juwan.platform.admin.room;

import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** 仅向管理员开放活跃房间监控及强制解散操作。 */
@RestController
@RequestMapping("/api/admin/rooms")
@RequiredArgsConstructor
public class AdminRoomController {

    private final AdminRoomService rooms;

    @GetMapping
    public ApiResponse<AdminRoomService.Monitor> list() {
        return ApiResponse.ok(rooms.list());
    }

    @PostMapping("/{roomCode}/dismiss")
    public ApiResponse<Void> dismiss(
            @PathVariable String roomCode,
            @RequestBody Dismiss input,
            HttpServletRequest request
    ) {
        rooms.dismiss(
                TokenAuthInterceptor.principal(request).userId(),
                roomCode,
                input.roomInstanceId(),
                input.reason()
        );
        return ApiResponse.ok(null);
    }

    public record Dismiss(String reason, UUID roomInstanceId) {
    }
}

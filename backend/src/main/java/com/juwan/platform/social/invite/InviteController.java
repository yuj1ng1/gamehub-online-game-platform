package com.juwan.platform.social.invite;

import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import com.juwan.platform.foundation.room.RoomService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仅普通账号可发送及接受好友免密邀约。 */
@RestController
@RequestMapping("/api/invites")
@RequiredArgsConstructor
public class InviteController {

    private final InviteService invites;

    @PostMapping
    public ApiResponse<Void> send(@Valid @RequestBody InviteInput input, HttpServletRequest request) {
        invites.send(TokenAuthInterceptor.principal(request), input.friendUserId());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{inviteToken}/accept")
    public ApiResponse<RoomService.Admission> accept(@PathVariable String inviteToken, HttpServletRequest request) {
        return ApiResponse.ok(invites.accept(TokenAuthInterceptor.principal(request), inviteToken));
    }

    public record InviteInput(@NotNull @Positive Long friendUserId) {
    }
}

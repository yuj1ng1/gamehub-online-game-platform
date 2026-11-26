package com.juwan.platform.social.friend;

import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 好友 REST 接口，普通账号权限由统一拦截器校验。 */
@RestController
@RequestMapping("/api/friends")
@RequiredArgsConstructor
public class FriendController {

    private final FriendService friends;

    @GetMapping("/search")
    public ApiResponse<FriendService.SearchResult> search(@RequestParam String keyword, HttpServletRequest request) {
        return ApiResponse.ok(friends.search(userId(request), keyword));
    }

    @PostMapping("/requests")
    public ApiResponse<Map<String, Long>> request(@Valid @RequestBody Apply input, HttpServletRequest request) {
        long requestId = friends.request(userId(request), input.targetUserId());
        return ApiResponse.ok(Map.of("requestId", requestId));
    }

    @GetMapping("/requests")
    public ApiResponse<List<FriendService.FriendRequest>> pending(HttpServletRequest request) {
        return ApiResponse.ok(friends.pending(userId(request)));
    }

    @PostMapping("/requests/{requestId}/handle")
    public ApiResponse<Void> handle(
            @PathVariable long requestId,
            @Valid @RequestBody Decision input,
            HttpServletRequest request
    ) {
        friends.handle(
                userId(request),
                requestId,
                input.action()
        );
        return ApiResponse.ok(null);
    }

    @GetMapping
    public ApiResponse<List<FriendService.Friend>> list(HttpServletRequest request) {
        return ApiResponse.ok(friends.list(userId(request)));
    }

    @DeleteMapping("/{friendUserId}")
    public ApiResponse<Void> remove(@PathVariable long friendUserId, HttpServletRequest request) {
        friends.remove(userId(request), friendUserId);
        return ApiResponse.ok(null);
    }

    private long userId(HttpServletRequest request) {
        return TokenAuthInterceptor.principal(request).userId();
    }

    public record Apply(@NotNull @Positive Long targetUserId) {
    }

    public record Decision(@NotNull FriendService.Action action) {
    }
}

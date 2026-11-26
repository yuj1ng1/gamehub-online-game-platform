package com.juwan.platform.admin.user;

import com.juwan.platform.admin.user.AdminUserService.Account;
import com.juwan.platform.admin.user.AdminUserService.Filter;
import com.juwan.platform.admin.user.AdminUserService.Moderation;
import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.common.api.PageResult;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.SysUser.Status;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 后台账号列表、禁言、封禁与解封入口。 */
@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
public class AdminUserController {

    private final AdminUserService users;

    @GetMapping
    public ApiResponse<PageResult<Account>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Status status,
            @RequestParam(required = false) Role role,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(users.list(new Filter(
                keyword,
                status,
                role,
                page,
                size
        )));
    }

    @PostMapping("/{userId}/mute")
    public ApiResponse<Void> mute(
            @PathVariable long userId,
            @RequestBody Moderation input,
            HttpServletRequest request
    ) {
        users.mute(
                adminId(request),
                userId,
                input
        );
        return ApiResponse.ok(null);
    }

    @PostMapping("/{userId}/ban")
    public ApiResponse<Void> ban(
            @PathVariable long userId,
            @RequestBody Moderation input,
            HttpServletRequest request
    ) {
        users.ban(
                adminId(request),
                userId,
                input
        );
        return ApiResponse.ok(null);
    }

    @PostMapping("/{userId}/unban")
    public ApiResponse<Void> unban(
            @PathVariable long userId,
            @RequestBody Moderation input,
            HttpServletRequest request
    ) {
        users.unban(
                adminId(request),
                userId,
                input.reason()
        );
        return ApiResponse.ok(null);
    }

    private long adminId(HttpServletRequest request) {
        return TokenAuthInterceptor.principal(request).userId();
    }
}

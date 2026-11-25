package com.juwan.platform.foundation.auth;

import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.common.filter.ClientAddress;
import com.juwan.platform.foundation.session.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 混合身份认证与账号资料 HTTP 入口。 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService auth;
    private final SessionService lifecycle;
    private final ClientAddress clientAddress;

    @PostMapping("/auth/guest")
    public ApiResponse<AuthService.Login> guest(
            @RequestBody AuthService.GuestInput input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(auth.guest(input, clientAddress.resolve(request)));
    }

    @PostMapping("/auth/register")
    public ApiResponse<Void> register(
            @RequestBody AuthService.RegisterInput input,
            HttpServletRequest request
    ) {
        auth.register(input, clientAddress.resolve(request));
        return ApiResponse.ok(null);
    }

    @PostMapping("/auth/login")
    public ApiResponse<AuthService.Login> login(
            @RequestBody AuthService.LoginInput input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(auth.login(input, clientAddress.resolve(request)));
    }

    @PostMapping("/auth/logout")
    public ApiResponse<Void> logout(HttpServletRequest request) {
        lifecycle.logout(TokenAuthInterceptor.principal(request));
        return ApiResponse.ok(null);
    }

    @GetMapping("/users/me")
    public ApiResponse<AuthService.Profile> profile(HttpServletRequest request) {
        return ApiResponse.ok(auth.profile(TokenAuthInterceptor.principal(request)));
    }

    @PatchMapping("/users/me")
    public ApiResponse<AuthService.Profile> updateProfile(
            @RequestBody AuthService.ProfileInput input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(auth.updateProfile(TokenAuthInterceptor.principal(request), input));
    }

    @PutMapping("/users/me/password")
    public ApiResponse<Void> changePassword(
            @RequestBody AuthService.PasswordInput input,
            HttpServletRequest request
    ) {
        auth.changePassword(TokenAuthInterceptor.principal(request), input);
        return ApiResponse.ok(null);
    }
}

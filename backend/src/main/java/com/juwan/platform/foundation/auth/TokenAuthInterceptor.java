package com.juwan.platform.foundation.auth;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.util.TokenSigner.Role;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

import java.util.Set;

/** HTTP 凭证入口，认证成功后把当前角色和凭证代次附在请求上。 */
@Component
@RequiredArgsConstructor
public class TokenAuthInterceptor implements HandlerInterceptor {

    private static final String PRINCIPAL = TokenAuthInterceptor.class.getName() + ".principal";
    private static final String BEARER = "Bearer ";
    private static final Set<String> PUBLIC_POSTS = Set.of(
            "/api/auth/guest",
            "/api/auth/register",
            "/api/auth/login"
    );

    private final AuthService auth;

    @Override
    public boolean preHandle(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler
    ) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        if (request.getMethod().equals("POST") && PUBLIC_POSTS.contains(path)) {
            return true;
        }

        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null
                || !authorization.regionMatches(
                        true,
                        0,
                        BEARER,
                        0,
                        BEARER.length()
                )) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }

        ActorPrincipal principal = auth.authenticate(authorization.substring(BEARER.length()));
        requireRole(path, principal.role());
        request.setAttribute(PRINCIPAL, principal);
        return true;
    }

    public static ActorPrincipal principal(HttpServletRequest request) {
        Object principal = request.getAttribute(PRINCIPAL);
        if (!(principal instanceof ActorPrincipal actor)) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return actor;
    }

    private void requireRole(String path, Role role) {
        if ((isUnder(path, "/api/admin") && role != Role.ADMIN)
                || (isUnder(path, "/api/users/me") && role == Role.GUEST)
                || (role != Role.USER && (isUnder(path, "/api/friends")
                || isUnder(path, "/api/invites")
                || isUnder(path, "/api/stats")))) {
            throw new BizException(ErrorCode.FORBIDDEN_ROLE);
        }
    }

    private boolean isUnder(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}

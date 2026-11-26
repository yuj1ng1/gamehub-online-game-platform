package com.juwan.platform.admin.audit;

import com.juwan.platform.admin.audit.AdminAuditLogMapper.Action;
import com.juwan.platform.admin.audit.AdminAuditLogMapper.Entry;
import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.common.api.PageResult;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import com.juwan.platform.social.stats.LeaderboardService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端只读审计流水与手动榜单失效入口。 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminAuditController {

    private final AdminAuditLog audit;
    private final LeaderboardService boards;

    @GetMapping("/audit-logs")
    public ApiResponse<PageResult<Entry>> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(audit.list(page, size));
    }

    @PostMapping("/leaderboards/refresh")
    public ApiResponse<Void> refresh(HttpServletRequest request) {
        audit.append(
                TokenAuthInterceptor.principal(request).userId(),
                Action.LEADERBOARD_REFRESH,
                "LEADERBOARD",
                "ALL",
                "手动刷新五张榜单缓存",
                null
        );
        boards.invalidateAll();
        return ApiResponse.ok(null);
    }
}

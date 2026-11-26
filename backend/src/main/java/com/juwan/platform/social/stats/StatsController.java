package com.juwan.platform.social.stats;

import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 个人战绩需普通账号，榜单允许所有已认证身份访问。 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class StatsController {

    private final StatsService stats;
    private final LeaderboardService leaderboards;

    @GetMapping("/stats/me")
    public ApiResponse<StatsService.PersonalStats> me(HttpServletRequest request) {
        return ApiResponse.ok(stats.personal(TokenAuthInterceptor.principal(request).userId()));
    }

    @GetMapping("/leaderboards/{boardType}")
    public ApiResponse<Map<String, Object>> board(@PathVariable BoardType boardType, HttpServletRequest request) {
        return ApiResponse.ok(leaderboards.board(boardType, TokenAuthInterceptor.principal(request)));
    }
}

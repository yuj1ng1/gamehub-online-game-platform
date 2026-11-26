package com.juwan.platform.admin.catalog;

import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import com.juwan.platform.foundation.room.GameCode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 管理端配置游戏目录、排序与维护提示。 */
@RestController
@RequestMapping("/api/admin/games")
@RequiredArgsConstructor
public class AdminGameController {

    private final AdminGameService games;

    @GetMapping
    public ApiResponse<List<AdminGameService.ManagedGame>> list() {
        return ApiResponse.ok(games.list());
    }

    @PutMapping("/{gameCode}")
    public ApiResponse<AdminGameService.ManagedGame> update(
            @PathVariable GameCode gameCode,
            @RequestBody AdminGameService.Update input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(games.update(
                TokenAuthInterceptor.principal(request).userId(),
                gameCode,
                input
        ));
    }
}

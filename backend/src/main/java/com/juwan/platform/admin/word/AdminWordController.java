package com.juwan.platform.admin.word;

import com.juwan.platform.admin.word.AdminWordService.DrawInput;
import com.juwan.platform.admin.word.AdminWordService.Filter;
import com.juwan.platform.admin.word.AdminWordService.PairInput;
import com.juwan.platform.common.api.ApiResponse;
import com.juwan.platform.common.api.PageResult;
import com.juwan.platform.foundation.auth.TokenAuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 画猜词条、卧底词对各自独立维护，权限由统一拦截器校验。 */
@RestController
@RequestMapping("/api/admin/words")
@RequiredArgsConstructor
public class AdminWordController {

    private final AdminWordService words;

    @GetMapping("/draw-guess")
    public ApiResponse<PageResult<WordDrawGuess>> drawWords(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(words.drawWords(new Filter(
                keyword,
                category,
                enabled,
                page,
                size
        )));
    }

    @GetMapping("/undercover")
    public ApiResponse<PageResult<WordUndercoverPair>> pairs(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(words.undercoverWords(new Filter(
                keyword,
                category,
                enabled,
                page,
                size
        )));
    }

    @PostMapping("/draw-guess")
    public ApiResponse<WordDrawGuess> addDraw(@RequestBody DrawInput input, HttpServletRequest request) {
        return saveDraw(null, input, request);
    }

    @PutMapping("/draw-guess/{id}")
    public ApiResponse<WordDrawGuess> saveDraw(
            @PathVariable(required = false) Long id,
            @RequestBody DrawInput input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(words.saveDraw(
                adminId(request),
                id,
                input
        ));
    }

    @DeleteMapping("/draw-guess/{id}")
    public ApiResponse<Void> deleteDraw(@PathVariable long id, HttpServletRequest request) {
        words.deleteDraw(adminId(request), id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/undercover")
    public ApiResponse<WordUndercoverPair> addPair(@RequestBody PairInput input, HttpServletRequest request) {
        return savePair(null, input, request);
    }

    @PutMapping("/undercover/{id}")
    public ApiResponse<WordUndercoverPair> savePair(
            @PathVariable(required = false) Long id,
            @RequestBody PairInput input,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(words.savePair(
                adminId(request),
                id,
                input
        ));
    }

    @DeleteMapping("/undercover/{id}")
    public ApiResponse<Void> deletePair(@PathVariable long id, HttpServletRequest request) {
        words.deletePair(adminId(request), id);
        return ApiResponse.ok(null);
    }

    private long adminId(HttpServletRequest request) {
        return TokenAuthInterceptor.principal(request).userId();
    }
}

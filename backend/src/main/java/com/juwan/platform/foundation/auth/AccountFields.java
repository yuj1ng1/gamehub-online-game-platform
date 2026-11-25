package com.juwan.platform.foundation.auth;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.InputSanitizer;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** 在访客、注册与资料更新入口共用相同的字段校验。 */
@Component
@RequiredArgsConstructor
public class AccountFields {

    static final String DEFAULT_AVATAR = "avatar_01";
    private static final Pattern USERNAME = Pattern.compile("[a-zA-Z0-9_]{4,16}");
    private static final Pattern AVATAR = Pattern.compile("avatar_0[1-8]");

    private final SensitiveWordDfaFilter words;

    String username(String value) {
        if (value == null || !USERNAME.matcher(value).matches()) {
            throw fieldError("username", "用户名须为 4~16 位字母、数字或下划线");
        }
        requireClean(value, "username");
        return value;
    }

    boolean isUsername(String value) {
        return value != null && USERNAME.matcher(value).matches();
    }

    boolean isPassword(String value, int minimum) {
        if (value == null) {
            return false;
        }
        int length = value.codePointCount(0, value.length());
        return length >= minimum && length <= 20 && value.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    void requirePassword(String value, String field) {
        if (!isPassword(value, 6)) {
            throw fieldError(field, "密码须为 6~20 字符且不超过 72 字节");
        }
    }

    String nickname(String raw) {
        String value = InputSanitizer.sanitize(raw);
        if (value == null
                || value.codePoints().allMatch(point ->
                        Character.isWhitespace(point) || Character.isSpaceChar(point))) {
            throw fieldError("nickname", "昵称须为 2~12 字");
        }

        int length = value.codePointCount(0, value.length());
        if (length < 2 || length > 12) {
            throw fieldError("nickname", "昵称须为 2~12 字");
        }
        requireClean(value, "nickname");
        return value;
    }

    String avatar(String value) {
        if (value == null) {
            return DEFAULT_AVATAR;
        }
        if (!AVATAR.matcher(value).matches()) {
            throw fieldError("avatarCode", "请选择预设头像");
        }
        return value;
    }

    static BizException fieldError(String field, String message) {
        return new BizException(
                ErrorCode.PARAM_INVALID,
                message,
                new FieldError(field)
        );
    }

    private void requireClean(String value, String field) {
        try {
            words.requireClean(value);
        } catch (BizException exception) {
            throw new BizException(
                    exception.getErrorCode(),
                    exception.getMessage(),
                    new FieldError(field)
            );
        }
    }

    record FieldError(String field) {
    }
}

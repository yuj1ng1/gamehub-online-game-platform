package com.juwan.platform.admin;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.InputSanitizer;

/** 后台表单文本与列表分页参数的公共校验。 */
public final class AdminFields {

    private AdminFields() {
    }

    public static String text(
            String raw,
            String label,
            int maxLength,
            boolean required
    ) {
        String value = raw == null ? "" : InputSanitizer.sanitize(raw);
        if (required && value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请填写" + label);
        }
        if (value.codePointCount(0, value.length()) > maxLength) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + "最多 " + maxLength + " 字");
        }
        return value;
    }

    public static <T> Page<T> page(int number, int size) {
        if (number < 1 || size < 1 || size > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "页码从 1 开始，每页最多 100 条");
        }
        return new Page<>(number, size);
    }
}

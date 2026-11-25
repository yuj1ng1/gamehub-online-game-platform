package com.juwan.platform.common.filter;

import java.util.regex.Pattern;

/**
 * 对用户文本做入参净化，保留后续业务长度校验和前端文本插值所需的原始字符。
 */
public final class InputSanitizer {

    private static final Pattern ASCII_CONTROL_EXCEPT_LF = Pattern.compile("[\\p{Cntrl}&&[^\\n]]");

    private InputSanitizer() {
    }

    /**
     * 移除 ASCII 控制字符，保留正文中的换行，再清理首尾空白。
     *
     * @param text 原始文本，允许为空以便调用方区分字段缺省
     * @return 净化后的纯文本
     */
    public static String sanitize(String text) {
        if (text == null) {
            return null;
        }

        // 保留文本中的尖括号等字符，由前端以纯文本插值安全呈现。
        return ASCII_CONTROL_EXCEPT_LF.matcher(text)
                .replaceAll("")
                .trim();
    }
}

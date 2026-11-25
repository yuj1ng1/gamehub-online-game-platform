package com.juwan.platform.common.util;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 生成平台标识。房间码候选的占用去重以及对局序号的分配由调用方管理。
 */
public final class CodeGenerator {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();
    private static final Pattern ROOM_CODE = Pattern.compile("[1-9][0-9]{5}");

    private CodeGenerator() {
    }

    /**
     * 生成游客身份候选，供会话注册时检查冲突。
     *
     * @return G_ 前缀和 12 位十六进制随机字符
     */
    public static String guestActorId() {
        return "G_" + randomHex(6);
    }

    /**
     * 生成新的登录凭证代次 ID。
     *
     * @return 带 tk_ 前缀的随机标识
     */
    public static String tokenId() {
        return "tk_" + randomHex(16);
    }

    /**
     * 生成待占用的六位数字房间码。
     *
     * @return 100000 至 999999 的十进制字符串
     */
    public static String roomCode() {
        return Integer.toString(RANDOM.nextInt(100_000, 1_000_000));
    }

    /**
     * 按北京时间拼接对局号。同日期同房号复用时，调用方必须继续使用未占用的序号。
     *
     * @param roomCode 六位房间码
     * @param sequence 对局序号，同日期同房号唯一且从 1 开始
     * @param startedAt 开局时刻
     * @return M 开头的对局编号
     */
    public static String matchNo(
            String roomCode,
            long sequence,
            Instant startedAt
    ) {
        if (roomCode == null || !ROOM_CODE.matcher(roomCode).matches() || sequence < 1 || startedAt == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "对局编号参数不合法");
        }

        String date = ClockUtil.toBusinessTime(startedAt)
                .toLocalDate()
                .format(DateTimeFormatter.BASIC_ISO_DATE);
        return String.format(
                Locale.ROOT,
                "M%s_%s_%04d",
                date,
                roomCode,
                sequence
        );
    }

    private static String randomHex(int byteCount) {
        byte[] bytes = new byte[byteCount];
        RANDOM.nextBytes(bytes);
        return HEX.formatHex(bytes);
    }
}

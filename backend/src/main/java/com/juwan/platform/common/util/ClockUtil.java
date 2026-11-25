package com.juwan.platform.common.util;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 提供协议时间戳和北京时间转换，避免依赖 JVM 所在机器的默认时区。
 */
public final class ClockUtil {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private ClockUtil() {
    }

    /**
     * 获取服务端协议使用的 Unix 毫秒时间戳。
     *
     * @return 当前毫秒时间戳
     */
    public static long nowMillis() {
        return Instant.now().toEpochMilli();
    }

    /**
     * 将同一时刻转换成北京时间，供数据库本地时间和对局编号使用。
     *
     * @param instant 绝对时刻
     * @return 上海时区的日期时间
     */
    public static LocalDateTime toBusinessTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, BUSINESS_ZONE);
    }
}

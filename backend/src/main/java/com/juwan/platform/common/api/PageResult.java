package com.juwan.platform.common.api;

import java.util.List;

/**
 * 分页结果载荷，页码从 1 开始，total 为筛选后的总记录数。
 */
public record PageResult<T>(
        long page,
        long size,
        long total,
        List<T> items
) {

    public PageResult {
        items = List.copyOf(items);
    }
}

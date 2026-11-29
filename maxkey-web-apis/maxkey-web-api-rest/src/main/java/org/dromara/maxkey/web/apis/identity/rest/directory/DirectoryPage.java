package org.dromara.maxkey.web.apis.identity.rest.directory;

import java.util.List;

/**
 * 目录分页契约，版本用于消费者拒绝不完整的旧接口。
 * @param <T> 白名单资源类型
 * @param schemaVersion 契约版本
 * @param page 当前页，从一开始
 * @param records 本机构记录总数
 * @param totalPage 总页数
 * @param rows 当前页资源
 */
public record DirectoryPage<T>(int schemaVersion, int page, long records, long totalPage, List<T> rows) {
    /** 按固定页大小建立页元数据，不将空页当作读取失败。 */
    public static <T> DirectoryPage<T> of(int page, int pageSize, long records, List<T> rows) {
        return new DirectoryPage<>(1, page, records, (records + pageSize - 1) / pageSize, List.copyOf(rows));
    }
}

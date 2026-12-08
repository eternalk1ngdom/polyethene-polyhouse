package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 全站「开源资料库」公开只读检索入参 DTO。
 * 严格约束关键词长度、8 大技术赛道白名单、编程语言格式、排序白名单及有界分页（防深分页扫库与 SQL 注入）。
 * @param q 可选搜索关键词（匹配仓库名、中文定位与原始简介，最大 64 字符）
 * @param cat 可选技术赛道白名单代号（8 大赛道枚举）
 * @param lang 可选编程语言名称（最大 40 字符）
 * @param risingOnly 是否仅筛选早期潜力新星，缺省 false
 * @param sort 严格白名单排序代号（latest / days / peak_stars / total_stars），缺省 latest
 * @param page 页码（1～50），缺省 1
 * @param size 每页条数（1～20），缺省 12
 */
public record TrendArchiveSearchDTO(
        @Size(max = 64, message = "搜索关键词长度不能超过 64 个字符")
        String q,
        @Pattern(
                regexp = "^(AI_AGENT|AI_INFRA|FRONTEND|BACKEND|DEVTOOLS|DESKTOP|GRAPHICS|OTHER)$",
                message = "不支持的技术赛道筛选"
        )
        String cat,
        @Size(max = 40, message = "编程语言长度超出限制")
        @Pattern(regexp = "^[A-Za-z0-9#+._ -]{1,40}$", message = "编程语言格式不正确")
        String lang,
        Boolean risingOnly,
        @Pattern(
                regexp = "^(latest|days|peak_stars|total_stars)$",
                message = "不支持的排序方式"
        )
        String sort,
        @Min(value = 1, message = "页码不能小于 1")
        @Max(value = 50, message = "页码超出最大查询范围")
        Integer page,
        @Min(value = 1, message = "每页条数不能小于 1")
        @Max(value = 20, message = "每页条数不能超过 20")
        Integer size
) {
    /** 默认排序方式：最近上榜优先。 */
    public static final String DEFAULT_SORT = "latest";
    /** 默认页码。 */
    public static final int DEFAULT_PAGE = 1;
    /** 默认每页条数。 */
    public static final int DEFAULT_SIZE = 12;

    /** 空白字符串统一归一为 null，缺失的分页与排序参数自动填默认值。 */
    public TrendArchiveSearchDTO {
        q = normalizeBlank(q);
        cat = normalizeBlank(cat);
        lang = normalizeBlank(lang);
        risingOnly = Boolean.TRUE.equals(risingOnly);
        String trimmedSort = normalizeBlank(sort);
        sort = trimmedSort == null ? DEFAULT_SORT : trimmedSort;
        page = page == null ? DEFAULT_PAGE : page;
        size = size == null ? DEFAULT_SIZE : size;
    }

    private static String normalizeBlank(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

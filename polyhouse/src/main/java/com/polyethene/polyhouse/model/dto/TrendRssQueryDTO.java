package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 星潮 RSS 订阅源可选筛选入参；严格白名单校验赛道与编程语言，拒绝注入或畸形查询。
 * @param cat 可选技术赛道筛选（8 大赛道枚举白名单）
 * @param lang 可选主编程语言筛选（最大 40 字符安全字符集）
 */
public record TrendRssQueryDTO(
        @Pattern(regexp = "AI_AGENT|AI_INFRA|DEVTOOLS|FRONTEND|BACKEND|SYSTEMS|DATA_DB|SECURITY",
                message = "技术分类不在支持范围内")
        String cat,
        @Size(max = 40, message = "编程语言长度不能超过 40 字符")
        @Pattern(regexp = "[A-Za-z0-9#+._/ -]+", message = "编程语言包含非法字符")
        String lang) {
    /** 将纯空白字符串归一化为 null，避免未筛选场景被误判为非法参数。 */
    public TrendRssQueryDTO {
        cat = normalize(cat);
        lang = normalize(lang);
    }

    private static String normalize(String raw) {
        if (raw == null) return null;
        String trimmed = raw.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

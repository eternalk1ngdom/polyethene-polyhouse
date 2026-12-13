package com.polyethene.polyhouse.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;

/**
 * 星潮 RSS 订阅源公网地址配置；所有条目链接严格基于受控服务端配置拼接，绝不信任请求头 Host。
 * @param publicBaseUrl 站点公开前端基准地址（默认官方 GitHub Pages 地址，自动规范化去除尾部斜杠）
 */
@ConfigurationProperties("polyhouse.trend")
public record TrendRssProperties(String publicBaseUrl) {
    /** 默认公网基准地址，未显式配置或配置非法时安全回落至此。 */
    public static final String DEFAULT_PUBLIC_BASE_URL = "https://eternalk1ngdom.github.io/polyethene-polyhouse";

    /** 校验并规范化公网基准 URL，仅接受 http/https 绝对地址且不含控制字符或查询片段。 */
    public TrendRssProperties {
        publicBaseUrl = sanitizeBaseUrl(publicBaseUrl);
    }

    /** 将配置值清洗为不含尾斜杠的合法 http/https 基准地址，非法值静默回落默认公网地址。 */
    public static String sanitizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PUBLIC_BASE_URL;
        }
        String trimmed = raw.strip();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if ((!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getHost().isBlank()
                    || uri.getQuery() != null || uri.getFragment() != null) {
                return DEFAULT_PUBLIC_BASE_URL;
            }
            return trimmed;
        } catch (IllegalArgumentException invalid) {
            return DEFAULT_PUBLIC_BASE_URL;
        }
    }
}

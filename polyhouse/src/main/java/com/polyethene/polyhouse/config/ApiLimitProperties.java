package com.polyethene.polyhouse.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 全站与星潮统一分级限流配置，启动时严格校验所有边界值，防止误配导致静默失效：
 * - 全站总闸（api）：约束单实例最大并发与突发上限，兜底 Render 512MB 内存与 TiDB 3 连接；
 * - L1（login）：登录鉴权最高防线，防口令爆破；
 * - L2（sensitive / trendManageWrite）：敏感账号变更与星潮付费/写操作，严格控速与并发；
 * - L3（trendManageRead）：星潮发布台管理只读查询，与写桶隔离防误伤；
 * - L4（trendRead）：星潮公开只读阅读，配合前后端双层缓存后合理放宽突发与并发。
 */
@Validated
@ConfigurationProperties("polyhouse.api-limits")
public record ApiLimitProperties(
        @NotNull @Valid Budget api,
        @NotNull @Valid Budget login,
        @NotNull @Valid Budget sensitive,
        @NotNull @Valid Budget trendManageWrite,
        @NotNull @Valid Budget trendManageRead,
        @NotNull @Valid Budget trendRead
) {

    /**
     * 单个限流桶预算参数。
     *
     * @param requestsPerMinute 每分钟持续放行速率
     * @param burst             短时允许的最大突发令牌数
     * @param concurrent        允许同时在途执行的最大并发请求数
     */
    public record Budget(
            @Min(1) @Max(60_000) int requestsPerMinute,
            @Min(1) @Max(1_000) int burst,
            @Min(1) @Max(64) int concurrent
    ) { }
}

package com.polyethene.polyhouse.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;

/**
 * 星潮入口体积与分级限流装配：与 ProductionConfig 共用 ApiLimitProperties 统一预算源，
 * 拒绝发生在身份存储与数据库之前，不改变既有全站总闸顺序。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({TrendProperties.class, TrendRssProperties.class, TrendAiProperties.class,
        TrendJobProperties.class, TrendScheduleProperties.class, TrendBriefingProperties.class,
        TrendPeriodBoardProperties.class, TrendCacheProperties.class, ApiLimitProperties.class})
public class TrendConfiguration {
    /** 本地与生产都先限定 JSON 读取体积；生产全站已检查的缓冲请求仍受相同上界保护。 */
    @Bean
    public FilterRegistrationBean<ApiBodyLimitFilter> trendManagementBody(ObjectMapper json) {
        var registration = new FilterRegistrationBean<>(new ApiBodyLimitFilter(json));
        registration.setName("trendManagementBody");
        registration.addUrlPatterns("/api/manage/trend/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 15);
        return registration;
    }

    /**
     * 先于会话 Redis 和数据库拒绝星潮管理入口过载；共享地址使用同一预算，伪造头不能增加额度。
     * 写/付费操作（POST 等）走 L2 严格写预算（trendManageWrite），只读查询（GET/HEAD）走 L3 管理读预算（trendManageRead）。
     */
    @Bean
    public FilterRegistrationBean<ApiRequestLimitFilter> trendManagementLimit(ObjectMapper json,
                                                                              ApiLimitProperties limits) {
        var readBudget = new ApiRequestBudget(limits.trendManageRead(), System::nanoTime);
        var writeBudget = new ApiRequestBudget(limits.trendManageWrite(), System::nanoTime);
        var registration = new FilterRegistrationBean<>(new ApiRequestLimitFilter(json, request -> {
            String method = request.getMethod();
            if (HttpMethod.OPTIONS.matches(method)) {
                return null;
            }
            return HttpMethod.GET.matches(method) || HttpMethod.HEAD.matches(method) ? readBudget : writeBudget;
        }));
        registration.setName("trendManagementLimit");
        registration.addUrlPatterns("/api/manage/trend/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 14);
        return registration;
    }

    /**
     * 星潮公开只读入口走 L4 公开读预算（trendRead），无来源键固定预算、不信任转发头；
     * 生产环境仍先经过原 CORS 和全站 api 总闸预算。
     */
    @Bean
    public FilterRegistrationBean<ApiRequestLimitFilter> trendReadLimit(ObjectMapper json,
                                                                        ApiLimitProperties limits) {
        var budget = new ApiRequestBudget(limits.trendRead(), System::nanoTime);
        var registration = new FilterRegistrationBean<>(new ApiRequestLimitFilter(json, request ->
                HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod()) ? budget : null));
        registration.setName("trendReadLimit");
        registration.addUrlPatterns("/api/trend/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 14);
        return registration;
    }
}

package com.polyethene.polyhouse.trend;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 直接加载项目的 Spring 配置，确保本机默认值和生产开关各自生效。 */
class TrendProfileDefaultsTest {
    @Test
    void ordinaryLocalRunEnablesReadingAndManualUpdatesOnly() {
        var environment = configuration(null, Map.of());
        assertThat(environment.getActiveProfiles()).isEmpty();
        assertFlag(environment, "enabled", true);
        assertFlag(environment, "jobs.enabled", true);
        assertFlag(environment, "ai.enabled", false);
        assertFlag(environment, "ai.thinking-enabled", false);
        assertThat(environment.getProperty("polyhouse.trend.ai.thinking-effort")).isEqualTo("low");
        assertFlag(environment, "schedule.enabled", false);
        assertFlag(environment, "schedule.catch-up-today", false);
        assertThat(environment.getProperty("polyhouse.trend.schedule.window-minutes", Integer.class)).isEqualTo(10);
        assertFlag(environment, "cache.enabled", false);
    }

    @Test
    void productionStillRequiresExplicitActivation() {
        var environment = configuration("prod", Map.of());
        assertThat(environment.getProperty("server.address")).isEqualTo("0.0.0.0");
        assertFlag(environment, "enabled", false);
        assertFlag(environment, "jobs.enabled", false);
        assertFlag(environment, "ai.enabled", false);
        assertFlag(environment, "ai.thinking-enabled", false);
        assertFlag(environment, "schedule.enabled", false);
        assertFlag(environment, "schedule.catch-up-today", true);
        assertThat(environment.getProperty("polyhouse.trend.schedule.window-minutes", Integer.class)).isEqualTo(90);
    }

    @Test
    void explicitSettingsOverrideTheProfileDefaults() {
        var local = configuration(null, Map.of("POLYHOUSE_TREND_ENABLED", "false",
                "POLYHOUSE_TREND_JOBS_ENABLED", "false",
                "POLYHOUSE_TREND_AI_THINKING_ENABLED", "true"));
        assertFlag(local, "enabled", false);
        assertFlag(local, "jobs.enabled", false);
        assertFlag(local, "ai.thinking-enabled", true);

        var production = configuration("prod", Map.of("POLYHOUSE_TREND_ENABLED", "true",
                "POLYHOUSE_TREND_JOBS_ENABLED", "true",
                "POLYHOUSE_TREND_SCHEDULE_CATCH_UP_TODAY", "false"));
        assertFlag(production, "enabled", true);
        assertFlag(production, "jobs.enabled", true);
        assertFlag(production, "ai.enabled", false);
        assertFlag(production, "ai.thinking-enabled", false);
        assertFlag(production, "schedule.enabled", false);
        assertFlag(production, "schedule.catch-up-today", false);
    }

    @Test
    void unifiedApiLimitTiersPreserveSecurityHierarchyAcrossLocalAndProd() {
        for (String profile : new String[] {null, "prod"}) {
            var env = configuration(profile, Map.of());
            int apiRpm = limitInt(env, "api.requests-per-minute");
            int apiBurst = limitInt(env, "api.burst");
            int apiConcurrent = limitInt(env, "api.concurrent");

            int loginRpm = limitInt(env, "login.requests-per-minute");
            int loginBurst = limitInt(env, "login.burst");
            int loginConcurrent = limitInt(env, "login.concurrent");

            int sensitiveBurst = limitInt(env, "sensitive.burst");
            int sensitiveConcurrent = limitInt(env, "sensitive.concurrent");

            int manageWriteBurst = limitInt(env, "trend-manage-write.burst");
            int manageWriteConcurrent = limitInt(env, "trend-manage-write.concurrent");

            int manageReadBurst = limitInt(env, "trend-manage-read.burst");
            int manageReadConcurrent = limitInt(env, "trend-manage-read.concurrent");

            int trendReadRpm = limitInt(env, "trend-read.requests-per-minute");
            int trendReadBurst = limitInt(env, "trend-read.burst");
            int trendReadConcurrent = limitInt(env, "trend-read.concurrent");

            // 守住 Render 512MB + TiDB 3 连接底线：全站总并发封顶 6，L1 登录严控并发 1、L2 写并发 2。
            assertThat(apiConcurrent).isEqualTo(6);
            assertThat(loginConcurrent).isEqualTo(1);
            assertThat(loginRpm).isLessThanOrEqualTo(30);
            assertThat(sensitiveConcurrent).isEqualTo(2);
            assertThat(manageWriteConcurrent).isEqualTo(2);
            assertThat(manageReadConcurrent).isEqualTo(2);
            // L4 公开读合理放宽，但突发与并发均受全站总闸约束，避免生产被全站突发截胡。
            assertThat(trendReadRpm).isEqualTo(180);
            assertThat(trendReadBurst).isEqualTo(30);
            assertThat(trendReadConcurrent).isEqualTo(4);
            assertThat(apiBurst).isGreaterThanOrEqualTo(trendReadBurst);
            assertThat(apiRpm).isGreaterThanOrEqualTo(trendReadRpm);
            assertThat(trendReadBurst).isGreaterThan(manageReadBurst);
            assertThat(manageReadBurst).isGreaterThan(manageWriteBurst);
            assertThat(sensitiveBurst).isGreaterThanOrEqualTo(loginBurst);
        }
    }

    private static int limitInt(ConfigurableEnvironment environment, String suffix) {
        Integer value = environment.getProperty("polyhouse.api-limits." + suffix, Integer.class);
        assertThat(value).as("polyhouse.api-limits." + suffix).isNotNull();
        return value;
    }

    private static ConfigurableEnvironment configuration(String profile, Map<String, Object> flags) {
        var environment = new StandardEnvironment();
        // 测试只接收本用例的环境变量，不依赖执行机已有的 IDE 或 CI 设置。
        var sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, flags));
        if (profile != null) environment.setActiveProfiles(profile);
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        return environment;
    }

    private static void assertFlag(ConfigurableEnvironment environment, String flag, boolean enabled) {
        assertThat(environment.getProperty("polyhouse.trend." + flag, Boolean.class)).isEqualTo(enabled);
    }
}

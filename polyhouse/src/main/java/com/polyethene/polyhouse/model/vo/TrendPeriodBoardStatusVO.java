package com.polyethene.polyhouse.model.vo;

/**
 * 屋主发布台「官方周/月榜同步」控制卡只读状态视图（严格脱敏，禁缓存）。
 *
 * @param tableAvailable       006_trend_period_boards.sql 是否已完成迁移
 * @param moduleEnabled        星潮总开关是否开启
 * @param autoEnabled          每周一/每月 1 日自动采编是否处于激活状态（综合总闸、配置开关与急停状态）
 * @param autoConfigured       当前运行环境是否配置开启自动周期采编（本地默认 false 仅手动防误抓外网；生产 application-prod.yml 默认 true 每周一 07:00 / 每月 1 日 07:15 自动）
 * @param schedulePaused       星潮自动采集急停开关是否处于暂停态
 * @param maxNewInsightsPerRun 单次周/月榜补解读上限（0～25）
 * @param currentWeeklyPeriod  当前北京时间 ISO 周期号（如 2026-W50）
 * @param currentMonthlyPeriod 当前北京时间月期号（如 2026-12）
 * @param latestWeekly         最近一期已发布周榜摘要，暂无为 null
 * @param latestMonthly        最近一期已发布月榜摘要，暂无为 null
 */
public record TrendPeriodBoardStatusVO(boolean tableAvailable,
                                       boolean moduleEnabled,
                                       boolean autoEnabled,
                                       boolean autoConfigured,
                                       boolean schedulePaused,
                                       int maxNewInsightsPerRun,
                                       String currentWeeklyPeriod,
                                       String currentMonthlyPeriod,
                                       TrendPeriodBoardSummaryVO latestWeekly,
                                       TrendPeriodBoardSummaryVO latestMonthly) {
}

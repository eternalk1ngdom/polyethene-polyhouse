package com.polyethene.polyhouse.service.trend;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.time.temporal.ValueRange;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 官方周榜/月榜期号计算与严格白名单校验纯函数（固定北京时间 Asia/Shanghai）。
 */
public final class TrendPeriodBoardKeys {
    /** 榜单类型：官方周榜。 */
    public static final String TYPE_WEEKLY = "WEEKLY";
    /** 榜单类型：官方月榜。 */
    public static final String TYPE_MONTHLY = "MONTHLY";
    /** 星潮业务统一北京时间时区。 */
    public static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    /** 周榜自动采编开放时刻：每周一 07:00（北京时间）。 */
    public static final LocalTime WEEKLY_OPEN_TIME = LocalTime.of(7, 0);
    /** 月榜自动采编开放时刻：每月 1 日 07:15（北京时间）。 */
    public static final LocalTime MONTHLY_OPEN_TIME = LocalTime.of(7, 15);

    private static final Pattern WEEKLY_PATTERN = Pattern.compile("^(20[2-9][0-9])-W(0[1-9]|[1-4][0-9]|5[0-3])$");
    private static final Pattern MONTHLY_PATTERN = Pattern.compile("^(20[2-9][0-9])-(0[1-9]|1[0-2])$");

    private TrendPeriodBoardKeys() { }

    /** 判断榜单类型是否属于固定白名单 WEEKLY / MONTHLY。 */
    public static boolean isValidBoardType(String boardType) {
        return TYPE_WEEKLY.equals(boardType) || TYPE_MONTHLY.equals(boardType);
    }

    /** 将榜单类型映射为上游固定周期白名单。 */
    public static GithubTrendingParser.PeriodSince toPeriodSince(String boardType) {
        if (TYPE_WEEKLY.equals(boardType)) {
            return GithubTrendingParser.PeriodSince.WEEKLY;
        }
        if (TYPE_MONTHLY.equals(boardType)) {
            return GithubTrendingParser.PeriodSince.MONTHLY;
        }
        throw new IllegalArgumentException("Unsupported boardType");
    }

    /** 按北京时间计算指定瞬间对应的当前周榜或月榜期号键（YYYY-Www 或 YYYY-MM）。 */
    public static String currentPeriodKey(String boardType, Instant instant) {
        LocalDate date = instant.atZone(BEIJING).toLocalDate();
        return periodKeyForDate(boardType, date);
    }

    /** 按北京日期计算周榜 ISO 周键（YYYY-Www）或月榜键（YYYY-MM）。 */
    public static String periodKeyForDate(String boardType, LocalDate beijingDate) {
        if (TYPE_WEEKLY.equals(boardType)) {
            int weekYear = beijingDate.get(IsoFields.WEEK_BASED_YEAR);
            int week = beijingDate.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            return String.format("%04d-W%02d", weekYear, week);
        }
        if (TYPE_MONTHLY.equals(boardType)) {
            return YearMonth.from(beijingDate).toString();
        }
        throw new IllegalArgumentException("Unsupported boardType");
    }

    /**
     * 严格校验期号键格式与日历合法性（例如拒绝不存在第 53 周的年份的 YYYY-W53）。
     */
    public static boolean isValidPeriodKey(String boardType, String periodKey) {
        if (periodKey == null || periodKey.isBlank()) {
            return false;
        }
        if (TYPE_WEEKLY.equals(boardType)) {
            Matcher matcher = WEEKLY_PATTERN.matcher(periodKey);
            if (!matcher.matches()) {
                return false;
            }
            int weekYear = Integer.parseInt(matcher.group(1));
            int week = Integer.parseInt(matcher.group(2));
            // 每年 1 月 4 日恒属于该 ISO 周年第 1 周，用其精确查询该年最大周数（52 或 53）。
            LocalDate anchor = LocalDate.of(weekYear, 1, 4);
            ValueRange range = anchor.range(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            return week >= range.getMinimum() && week <= range.getMaximum();
        }
        if (TYPE_MONTHLY.equals(boardType)) {
            return MONTHLY_PATTERN.matcher(periodKey).matches();
        }
        return false;
    }

    /**
     * 判断当前北京时间是否已进入当期自动采编开放窗口：
     * - 周榜：当周周一 07:00 及以后（周一早间起任意唤醒时刻可补齐当周一次，周日/下周一零点前未超期，同周期严格防重）；
     * - 月榜：当月 1 日 07:15 及以后（每月 1 日早间起任意唤醒时刻可补齐当月一次，同月严格防重）。
     */
    public static boolean isAutoWindowOpen(String boardType, Instant instant) {
        ZonedDateTime beijing = instant.atZone(BEIJING);
        LocalDate date = beijing.toLocalDate();
        LocalTime time = beijing.toLocalTime();
        if (TYPE_WEEKLY.equals(boardType)) {
            return date.getDayOfWeek() != DayOfWeek.MONDAY || !time.isBefore(WEEKLY_OPEN_TIME);
        }
        if (TYPE_MONTHLY.equals(boardType)) {
            return date.getDayOfMonth() != 1 || !time.isBefore(MONTHLY_OPEN_TIME);
        }
        return false;
    }
}

package com.polyethene.polyhouse.trend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendWindowQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendWindowStatsVO;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.trend.TrendMonthWindowAggregator;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.BadSqlGrammarException;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@DisplayName("30 日多周期风向轻聚合与服务边界")
class TrendMonthWindowAggregatorTest {

    @Test
    @DisplayName("收齐 30 份有效更新时自动跳过冻榜日且受 45 日自然跨度硬刹车约束")
    void collectsUpToThirtyEffectiveDaysWithFreezeSkipAndFortyFiveDayCap() {
        LocalDate anchor = LocalDate.of(2026, 12, 31);
        List<TrendRepoAppearanceRecord> appearances = new ArrayList<>();
        Map<String, TrendRepoCatalogRecord> catalog = new HashMap<>();

        // 构造 48 天历史：其中每隔 5 天有 1 天是 UNCHANGED 冻榜日、1 天缺采，测试 45 日硬刹车与 30 份上限。
        LocalDate lastEffective = null;
        for (int offset = 47; offset >= 0; offset--) {
            LocalDate day = anchor.minusDays(offset);
            if (offset % 11 == 5) {
                // 模拟缺采日（不写入流水）
                continue;
            }
            boolean unchanged = offset % 7 == 2 && lastEffective != null;
            String status = unchanged ? TrendSnapshotDiffer.STATUS_UNCHANGED : TrendSnapshotDiffer.STATUS_UPDATED;
            LocalDate dupOf = unchanged ? lastEffective : null;
            if (!unchanged) lastEffective = day;

            String evergreenKey = "id:1001";
            appearances.add(appearance(evergreenKey, day, "acme/evergreen", 1, 5000L, 420L,
                    "Rust", "DEVTOOLS", "ANALYZED", status, dupOf, false));
            String dailyKey = "id:" + (2000 + offset);
            appearances.add(appearance(dailyKey, day, "acme/fresh-" + offset, 2, 1200L, 260L + offset,
                    offset % 2 == 0 ? "Python" : "TypeScript",
                    offset % 2 == 0 ? "AI_AGENT" : "FRONTEND",
                    "ANALYZED", status, dupOf, true));

            catalog.putIfAbsent(evergreenKey, catalogRecord(evergreenKey, "1001", "acme/evergreen", "Rust", "DEVTOOLS", "持续领跑的 Rust 工程工具"));
            catalog.putIfAbsent(dailyKey, catalogRecord(dailyKey, String.valueOf(2000 + offset), "acme/fresh-" + offset,
                    offset % 2 == 0 ? "Python" : "TypeScript", offset % 2 == 0 ? "AI_AGENT" : "FRONTEND", "每日新兴工具 #" + offset));
        }

        TrendWindowStatsVO stats = TrendMonthWindowAggregator.aggregate(anchor, appearances, catalog);

        assertThat(stats.windowDays()).isEqualTo(30);
        assertThat(stats.effectiveDays()).isEqualTo(30);
        assertThat(stats.coveredDays()).isEqualTo(30);
        assertThat(stats.naturalSpanDays()).isLessThanOrEqualTo(TrendMonthWindowAggregator.MAX_LOOKBACK_DAYS);
        assertThat(stats.windowStart()).isAfterOrEqualTo(anchor.minusDays(TrendMonthWindowAggregator.MAX_LOOKBACK_DAYS - 1));
        assertThat(stats.windowEnd()).isEqualTo(anchor);
        assertThat(stats.sampleStatus()).isEqualTo("SUFFICIENT");
        assertThat(stats.previousComparison()).isNull();
        assertThat(stats.duplicateDates()).isNotEmpty();
        assertThat(stats.missingDates()).isNotEmpty();
        assertThat(stats.dailyPulse()).hasSize(stats.naturalSpanDays());
        assertThat(stats.recurringRepos()).isNotEmpty();
        assertThat(stats.recurringRepos().getFirst().fullName()).isEqualTo("acme/evergreen");
        assertThat(stats.recurringRepos().getFirst().appearanceDays()).isEqualTo(30);
        assertThat(stats.recurringRepos().getFirst().definition()).isEqualTo("持续领跑的 Rust 工程工具");
        assertThat(stats.breakoutRepos()).isNotEmpty();
        assertThat(stats.languages()).extracting(TrendWindowStatsVO.LanguageStat::language)
                .contains("Rust", "Python", "TypeScript");
        assertThat(stats.turnoverRate()).isNotNull().isBetween(0.0, 1.0);
    }

    @Test
    @DisplayName("站内不足 30 份有效更新时渐进如实返回已归档份数，不报错且零跨月环比")
    void degradesProgressivelyWhenFewerThanThirtyEffectiveDaysArchived() {
        LocalDate anchor = LocalDate.of(2026, 12, 8);
        List<TrendRepoAppearanceRecord> appearances = new ArrayList<>();
        Map<String, TrendRepoCatalogRecord> catalog = new HashMap<>();

        for (int i = 0; i < 6; i++) {
            LocalDate day = anchor.minusDays(i);
            appearances.add(appearance("id:501", day, "acme/core", 1, 3000L, 200L,
                    "Go", "BACKEND", "ANALYZED", TrendSnapshotDiffer.STATUS_UPDATED, null, false));
            appearances.add(appearance("id:" + (600 + i), day, "acme/new-" + i, 2, 800L, 180L,
                    "Rust", "DEVTOOLS", "ANALYZED", TrendSnapshotDiffer.STATUS_UPDATED, null, true));
        }
        catalog.put("id:501", catalogRecord("id:501", "501", "acme/core", "Go", "BACKEND", "高性能服务端核心库"));

        TrendWindowStatsVO stats = TrendMonthWindowAggregator.aggregate(anchor, appearances, catalog);

        assertThat(stats.windowDays()).isEqualTo(30);
        assertThat(stats.effectiveDays()).isEqualTo(6);
        assertThat(stats.naturalSpanDays()).isEqualTo(6);
        assertThat(stats.sampleStatus()).isEqualTo("SUFFICIENT");
        assertThat(stats.previousComparison()).isNull();
        assertThat(stats.windowSummary().uniqueRepoCount()).isEqualTo(7);
        assertThat(stats.categories()).hasSize(2);
    }

    @ParameterizedTest(name = "服务层拒绝非法窗口天数 days={0}")
    @ValueSource(ints = {0, 1, 14, 29, 31, 90})
    void serviceRejectsUnsupportedDays(int invalidDays) {
        TrendMapper mapper = mock(TrendMapper.class);
        TrendRepoIndexMapper indexMapper = mock(TrendRepoIndexMapper.class);
        TrendReportService service = new TrendReportService(
                mapper, new ObjectMapper().findAndRegisterModules(), enabledProps(), null, Clock.systemUTC(), indexMapper);

        assertThatThrownBy(() -> service.window(new TrendWindowQueryDTO("DAILY", null, invalidDays)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_PARAMETER);
        verifyNoInteractions(mapper, indexMapper);
    }

    @Test
    @DisplayName("旧库未迁 005 时 30 日风向返回明确 SERVICE_UNAVAILABLE 且独立于 7 日热点缓存")
    void monthWindowGracefullyReportsServiceUnavailableWhen005MissingAndCachesIndependently() {
        TrendMapper mapper = mock(TrendMapper.class);
        TrendRepoIndexMapper indexMapper = mock(TrendRepoIndexMapper.class);
        LocalDate anchor = LocalDate.of(2026, 12, 8);
        when(mapper.latestHeader()).thenReturn(new TrendReportRecord("report-1", anchor, LocalDateTime.of(2026, 12, 8, 2, 0), null));
        when(indexMapper.findAppearancesInDateRange(anchor.minusDays(44), anchor))
                .thenThrow(new BadSqlGrammarException("select", "SELECT ...", new SQLException("Table doesn't exist")));

        TrendReportService service = new TrendReportService(
                mapper, new ObjectMapper().findAndRegisterModules(), enabledProps(), null, Clock.systemUTC(), indexMapper);

        assertThatThrownBy(() -> service.window(new TrendWindowQueryDTO("DAILY", null, 30)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("005")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.SERVICE_UNAVAILABLE);

        // 模拟迁移完成后首次查询命中数据库，第二次直接命中 30 日进程内热点缓存。
        reset(indexMapper);
        List<TrendRepoAppearanceRecord> rows = List.of(
                appearance("id:701", anchor, "acme/alpha", 1, 1000L, 240L, "Rust", "DEVTOOLS",
                        "ANALYZED", TrendSnapshotDiffer.STATUS_UPDATED, null, true)
        );
        when(indexMapper.findAppearancesInDateRange(anchor.minusDays(44), anchor)).thenReturn(rows);
        when(indexMapper.findCatalogByRepoKeys(anyList())).thenReturn(List.of(
                catalogRecord("id:701", "701", "acme/alpha", "Rust", "DEVTOOLS", "测试简介")
        ));

        TrendWindowStatsVO first = service.window(new TrendWindowQueryDTO("DAILY", null, 30));
        TrendWindowStatsVO second = service.window(new TrendWindowQueryDTO("DAILY", anchor.toString(), 30));

        assertThat(first.windowDays()).isEqualTo(30);
        assertThat(second.windowDays()).isEqualTo(30);
        verify(indexMapper, times(1)).findAppearancesInDateRange(any(), any());
    }

    private static TrendProperties enabledProps() {
        return new TrendProperties(true, null);
    }

    private static TrendRepoAppearanceRecord appearance(String repoKey, LocalDate date, String fullName, int rank,
                                                        Long totalStars, Long starsAdded, String lang, String cat,
                                                        String insightStatus, String boardStatus, LocalDate dupOf,
                                                        boolean risingStar) {
        return new TrendRepoAppearanceRecord(repoKey, date, fullName, rank, totalStars, starsAdded,
                lang, cat, insightStatus, boardStatus, dupOf, risingStar);
    }

    private static TrendRepoCatalogRecord catalogRecord(String repoKey, String repoId, String fullName,
                                                        String lang, String cat, String definition) {
        return new TrendRepoCatalogRecord(repoKey, repoId, fullName, "https://github.com/" + fullName,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 31), 5, 1, 1, 2000L, 420L, 420L,
                lang, cat, true, false, definition, "desc", LocalDateTime.ofInstant(Instant.parse("2026-12-31T02:00:00Z"), ZoneOffset.UTC));
    }
}

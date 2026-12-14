package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendAnnualQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendAnnualVO;
import com.polyethene.polyhouse.service.TrendAnnualService;
import com.polyethene.polyhouse.service.trend.TrendAnnualAggregator;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 星潮自有「年度风向（年榜）」005 轻表聚合器与只读服务离线单测。 */
class TrendAnnualTest {
    private static final Instant NOW_2026 = Instant.parse("2026-12-14T04:00:00Z");

    @Test void aggregatorSkipsFreezeDaysComputesTurnoverAndSeparatesEvergreenFromBreakout() {
        List<TrendRepoAppearanceRecord> rows = new ArrayList<>();
        Map<String, TrendRepoCatalogRecord> catalog = new LinkedHashMap<>();

        // 构造 12 个仓库，覆盖 2 个有效更新日（12-01、12-03）与 1 个同榜冻榜日（12-02，必须跳过不计入有效天数与霸榜天数）。
        LocalDate d1 = LocalDate.of(2026, 12, 1);
        LocalDate d2Freeze = LocalDate.of(2026, 12, 2);
        LocalDate d3 = LocalDate.of(2026, 12, 3);

        // 10 个常青项目：全部在 d1 和 d3 两个有效更新日出现（effectiveDays = 2），其中 #1 还在冻榜日 d2 出现（仍只能计 2 天！）。
        for (int i = 1; i <= 10; i++) {
            String key = "id:" + (1000 + i);
            String name = "acme/evergreen-" + i;
            String cat = i <= 6 ? "AI_AGENT" : "DEVTOOLS";
            String lang = i <= 5 ? "Python" : "Rust";
            rows.add(appearance(key, d1, name, i, 5000L, 120L + i, lang, cat, "UPDATED", null, i == 1));
            rows.add(appearance(key, d2Freeze, name, i, 5050L, 130L + i, lang, cat, "UNCHANGED", d1, i == 1));
            rows.add(appearance(key, d3, name, i, 5200L, 150L + i, lang, cat, "UPDATED", null, i == 1));
            catalog.put(key, catalogRow(key, String.valueOf(1000 + i), name, d1, d3, "常青定位 " + i));
        }

        // 2 个单日爆发黑马（仅在 d3 现身 1 天，但峰值涨星高达 980 / 760，与 Top 10 常青榜互补去重后进黑马榜）。
        rows.add(appearance("id:2001", d3, "acme/rocket-alpha", 11, 2200L, 980L, "Go", "AI_INFRA", "UPDATED", null, true));
        rows.add(appearance("id:2002", d3, "acme/rocket-beta", 12, 1800L, 760L, "TypeScript", "DEVTOOLS", "UPDATED", null, true));
        catalog.put("id:2001", catalogRow("id:2001", "2001", "acme/rocket-alpha", d3, d3, "单日爆发黑马 A"));
        catalog.put("id:2002", catalogRow("id:2002", "2002", "acme/rocket-beta", d3, d3, "单日爆发黑马 B"));

        TrendAnnualVO vo = TrendAnnualAggregator.aggregate(
                2026, LocalDate.of(2026, 12, 14), List.of(2026), rows, catalog);

        assertThat(vo.status()).isEqualTo(TrendAnnualVO.STATUS_READY);
        assertThat(vo.inProgress()).isTrue();
        assertThat(vo.effectiveDays()).isEqualTo(2);
        assertThat(vo.skippedFreezeDays()).isEqualTo(1);
        assertThat(vo.firstEffectiveDate()).isEqualTo(d1);
        assertThat(vo.latestEffectiveDate()).isEqualTo(d3);
        assertThat(vo.uniqueRepoCount()).isEqualTo(12);
        assertThat(vo.risingStarCount()).isEqualTo(3);
        // d3 共 12 仓，其中 2 仓相对 d1 为新面孔 -> 换血率 2/12 = 0.1667。
        assertThat(vo.averageTurnoverRate()).isEqualTo(0.1667);

        // 常青 Top 10 与爆发黑马 Top 5 严格互补无交集，且冻榜日绝不虚增有效上榜天数。
        assertThat(vo.evergreenRepos()).hasSize(10);
        assertThat(vo.evergreenRepos().getFirst().fullName()).isEqualTo("acme/evergreen-1");
        assertThat(vo.evergreenRepos().getFirst().effectiveDays()).isEqualTo(2);
        assertThat(vo.evergreenRepos().getFirst().definition()).isEqualTo("常青定位 1");

        assertThat(vo.breakoutRepos()).extracting(TrendAnnualVO.AnnualRepoItem::fullName)
                .containsExactly("acme/rocket-alpha", "acme/rocket-beta");
        assertThat(vo.breakoutRepos().getFirst().peakStarsAdded()).isEqualTo(980L);
        assertThat(vo.breakoutRepos().getFirst().risingStar()).isTrue();
        assertThat(vo.categories()).extracting(TrendAnnualVO.CategoryStat::category)
                .containsExactly("AI_AGENT", "DEVTOOLS", "AI_INFRA");
        assertThat(vo.languages().getFirst().language()).isEqualTo("Python");
    }

    @ParameterizedTest
    @ValueSource(ints = {1999, 2019, 2027, 2099})
    void serviceRejectsOutOfRangeOrFutureYears(int invalidYear) {
        var service = new TrendAnnualService(mock(TrendRepoIndexMapper.class), Clock.fixed(NOW_2026, ZoneOffset.UTC));
        assertThatThrownBy(() -> service.query(new TrendAnnualQueryDTO(invalidYear)))
                .isInstanceOf(BusinessException.class);
    }

    @Test void serviceDegradesWhen005UnmigratedAndCachesReadyAnnualResult() {
        var mapper = mock(TrendRepoIndexMapper.class);
        var service = new TrendAnnualService(mapper, Clock.fixed(NOW_2026, ZoneOffset.UTC));

        when(mapper.findAvailableYears())
                .thenThrow(new BadSqlGrammarException("select", "SELECT ...", new SQLException("no table")));
        assertThat(service.query(new TrendAnnualQueryDTO(2026)).status())
                .isEqualTo(TrendAnnualVO.STATUS_INDEX_UNAVAILABLE);

        // 恢复为已迁移状态，验证热缓存命中与 evictHotCache 生效。
        var freshMapper = mock(TrendRepoIndexMapper.class);
        var cachedService = new TrendAnnualService(freshMapper, Clock.fixed(NOW_2026, ZoneOffset.UTC));
        LocalDate d1 = LocalDate.of(2026, 12, 10);
        when(freshMapper.findAvailableYears()).thenReturn(List.of(2026));
        when(freshMapper.findAppearancesInDateRange(any(), any())).thenReturn(List.of(
                appearance("id:501", d1, "acme/annual-demo", 1, 3000L, 500L, "Rust", "DEVTOOLS", "UPDATED", null, true)));
        when(freshMapper.findCatalogByRepoKeys(anyList())).thenReturn(List.of(
                catalogRow("id:501", "501", "acme/annual-demo", d1, d1, "年度示例")));

        TrendAnnualVO first = cachedService.query(new TrendAnnualQueryDTO(null));
        TrendAnnualVO second = cachedService.query(new TrendAnnualQueryDTO(2026));
        assertThat(first.status()).isEqualTo(TrendAnnualVO.STATUS_READY);
        assertThat(first.year()).isEqualTo(2026);
        assertThat(second).isEqualTo(first);
        verify(freshMapper, times(1)).findAppearancesInDateRange(any(), any());

        cachedService.evictHotCache();
        cachedService.query(new TrendAnnualQueryDTO(2026));
        verify(freshMapper, times(2)).findAppearancesInDateRange(any(), any());
    }

    private static TrendRepoAppearanceRecord appearance(String key, LocalDate day, String name, int rank,
                                                        Long total, Long added, String lang, String cat,
                                                        String status, LocalDate dupOf, boolean rising) {
        return new TrendRepoAppearanceRecord(key, day, name, rank, total, added, lang, cat,
                "ANALYZED", status, dupOf, rising);
    }

    private static TrendRepoCatalogRecord catalogRow(String key, String repoId, String name,
                                                     LocalDate first, LocalDate latest, String def) {
        return new TrendRepoCatalogRecord(key, repoId, name, "https://github.com/" + name,
                first, latest, 2, 1, 1, 5000L, 500L, 400L, "Rust", "DEVTOOLS",
                true, true, def, "desc", LocalDateTime.ofInstant(NOW_2026, ZoneOffset.UTC));
    }
}

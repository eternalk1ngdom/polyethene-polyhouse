package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.service.trend.TrendRisingStarRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证早期潜力仓（潜力新星）确定性规则的全部边界、分支互斥与异常前置拦截。 */
class TrendRisingStarRuleTest {

    @ParameterizedTest(name = "{0}")
    @CsvSource(nullValues = "NULL", value = {
            "初露锋芒下界刚好命中, 1500, 150, false, true, EARLY_SPARK",
            "初露锋芒极早期小体量高增, 260, 180, false, true, EARLY_SPARK",
            "初露锋芒归档字段未知不误杀, 800, 200, NULL, true, EARLY_SPARK",
            "初露锋芒新增星差 1 未命中, 1500, 149, false, false, NULL",
            "高速起势 10% 增速边界刚好命中, 3000, 300, false, true, RAPID_SURGE",
            "高速起势上限 5000 星 500 涨星刚好命中, 5000, 500, false, true, RAPID_SURGE",
            "高速起势差 1 星未达 10% 增速, 3001, 300, false, false, NULL",
            "高速起势新增 301 星满足 3001 星 10% 增速, 3001, 301, false, true, RAPID_SURGE",
            "超出 5000 总星上限的大盘项目不标潜力新星, 5001, 2000, false, false, NULL",
            "1501 到 5000 之间新增不足 300 未命中, 1501, 299, false, false, NULL",
            "已归档仓库即便高增长也不标潜力新星, 600, 400, true, false, NULL",
            "总星缺失返回 false, NULL, 400, false, false, NULL",
            "新增星缺失返回 false, 600, NULL, false, false, NULL",
            "非法负星标返回 false, -10, 300, false, false, NULL"
    })
    void evaluatesRisingStarThresholdsAndGuards(String caseName, Long totalStars, Long starsAdded,
                                                Boolean archived, boolean expected, String expectedReason) {
        assertThat(TrendRisingStarRule.isRisingStar(totalStars, starsAdded, archived)).isEqualTo(expected);
        assertThat(TrendRisingStarRule.matchReason(totalStars, starsAdded, archived)).isEqualTo(expectedReason);
    }

    @Test
    void nullProjectReturnsFalse() {
        assertThat(TrendRisingStarRule.isRisingStar(null)).isFalse();
    }
}

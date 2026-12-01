package com.ozkaslibasar.financeproject.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.DailyReturnSeries;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparableRef;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonMetricsResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonPeriod;
import com.ozkaslibasar.financeproject.domain.model.comparison.CorrelationMatrixResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.EntityMetrics;
import com.ozkaslibasar.financeproject.domain.model.comparison.EntitySeries;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnWindow;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnsHeatmapResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskFreeRate;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskReturnResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.Side;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Comparison metrics, correlation matrix, risk-return points and returns heatmap. Expected values are computed
 * independently from the formulas in the domain semantics (not by running the calculator); every series ends on the
 * anchor 2026-03-31, one entry per calendar day.
 */
class ComparisonCalculatorTest {

    private static final LocalDate ANCHOR = LocalDate.parse("2026-03-31");
    private static final LocalDate LONG_AGO = LocalDate.parse("2024-01-01");
    private static final Instant NOW = Instant.parse("2026-04-01T09:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-03-31T21:00:00Z");
    private static final Instant AS_OF_LATER = Instant.parse("2026-03-31T22:00:00Z");

    private static final String BETA_NOTE = "beta needs a BIST 100 series, which has no approved source (UI2-Q8)";
    private static final String CORRELATION_NOTE = "correlation needs 20 common daily returns";
    private static final String MIXED_CURRENCY_NOTE =
            "entities use different base currencies; each return is in its own currency";

    private static final Map<String, RiskFreeRate> RF_TRY_ZERO = Map.of("TRY", new RiskFreeRate(bd("0"), "test"));

    private final ComparisonCalculator calculator = new ComparisonCalculator();

    // ---------------------------------------------------------------- fixtures

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static List<BigDecimal> alt(int n, String first, String second) {
        List<BigDecimal> values = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            values.add(bd(i % 2 == 0 ? first : second));
        }
        return values;
    }

    private static List<BigDecimal> same(int n, String value) {
        return alt(n, value, value);
    }

    private static List<BigDecimal> cycle(int n, String... pattern) {
        List<BigDecimal> values = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            values.add(bd(pattern[i % pattern.length]));
        }
        return values;
    }

    private static List<BigDecimal> doubled(List<BigDecimal> values) {
        return values.stream().map(v -> v == null ? null : v.multiply(bd("2"))).collect(Collectors.toList());
    }

    private static List<BigDecimal> withNullAt(List<BigDecimal> values, int index) {
        List<BigDecimal> copy = new ArrayList<>(values);
        copy.add(index, null);
        return copy;
    }

    private static List<BigDecimal> concat(List<BigDecimal> first, List<BigDecimal> second) {
        List<BigDecimal> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    private static DailyReturnSeries series(LocalDate firstHeld, List<BigDecimal> returns) {
        return series(firstHeld, returns, AS_OF, List.of());
    }

    private static DailyReturnSeries series(LocalDate firstHeld, List<BigDecimal> returns, Instant asOf,
                                            List<String> notes) {
        TreeMap<LocalDate, BigDecimal> map = new TreeMap<>();
        int size = returns.size();
        for (int i = 0; i < size; i++) {
            map.put(ANCHOR.minusDays(size - 1L - i), returns.get(i));
        }
        return new DailyReturnSeries(true, firstHeld, map, asOf, notes);
    }

    private static DailyReturnSeries neverHeld() {
        return new DailyReturnSeries(false, null, new TreeMap<>(), AS_OF, List.of());
    }

    private static EntitySeries portfolio(long id, String currency, DailyReturnSeries series) {
        return new EntitySeries(ComparableRef.portfolio(id), "P" + id, currency, series, null, List.of());
    }

    private static EntitySeries forced(ComparableRef ref, String label, String currency, AnalyticsStatus status,
                                       String note) {
        return new EntitySeries(ref, label, currency, null, status, List.of(note));
    }

    private static EntitySeries bist() {
        return EntitySeries.benchmark(ComparableRef.parse("BENCHMARK:BIST100"));
    }

    private static List<BigDecimal> row(String... values) {
        return Arrays.stream(values).map(v -> v == null ? null : bd(v)).collect(Collectors.toList());
    }

    private ComparisonMetricsResult metrics(EntitySeries a, EntitySeries b, ComparisonPeriod period,
                                            Map<String, RiskFreeRate> riskFree) {
        return calculator.metrics(a, b, period, ANCHOR, riskFree, NOW);
    }

    private static void assertAllNull(EntityMetrics m) {
        assertThat(m.periodReturn()).isNull();
        assertThat(m.volatility()).isNull();
        assertThat(m.sharpe()).isNull();
        assertThat(m.maxDrawdown()).isNull();
        assertThat(m.beta()).isNull();
        assertThat(m.bestDay()).isNull();
        assertThat(m.worstDay()).isNull();
        assertThat(m.positiveDayRatio()).isNull();
    }

    // ---------------------------------------------------------------- metrics: values

    @Test
    void metrics_alternatingPlusMinusOnePercent_coveredZeroRiskFree_matchesIndependentValues() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, returns));
        Map<String, RiskFreeRate> riskFree = Map.of("TRY", new RiskFreeRate(bd("0"), "TCMB policy rate"));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, riskFree);

        EntityMetrics m = result.a();
        assertThat(m.ref()).isEqualTo("PORTFOLIO:1");
        assertThat(m.label()).isEqualTo("P1");
        assertThat(m.periodReturn()).isEqualTo(bd("-0.001000"));
        assertThat(m.volatility()).isEqualTo(bd("0.162869"));
        // The window (2026-02-28, 2026-03-31] spans D = 31 calendar days. Wealth is (1.01 x 0.99)^10 = 0.9999^10 =
        // 0.99900045, so the annualised return is 0.99900045^(365 / 31) - 1 = -0.011706 and, with a zero risk-free
        // rate, Sharpe = -0.011706 / 0.162869 = -0.0719.
        assertThat(m.sharpe()).isEqualTo(bd("-0.0719"));
        assertThat(m.maxDrawdown()).isEqualTo(bd("-0.010891"));
        assertThat(m.beta()).isNull();
        assertThat(m.bestDay()).isEqualTo(bd("0.010000"));
        assertThat(m.worstDay()).isEqualTo(bd("-0.010000"));
        assertThat(m.positiveDayRatio()).isEqualTo(bd("0.500000"));
        assertThat(result.b()).isEqualTo(new EntityMetrics("PORTFOLIO:2", "P2", bd("-0.001000"), bd("0.162869"),
                bd("-0.0719"), bd("-0.010891"), null, bd("0.010000"), bd("-0.010000"), bd("0.500000")));
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.riskFreeRate()).isEqualTo(bd("0"));
        assertThat(result.riskFreeSource()).isEqualTo("TCMB policy rate");
        assertThat(result.asOf()).isEqualTo(AS_OF);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.notes()).containsExactly(BETA_NOTE);
    }

    @Test
    void metrics_twoPercentMinusOnePercent_withFivePercentRiskFree_matchesIndependentValues() {
        List<BigDecimal> returns = alt(20, "0.02", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, returns));
        Map<String, RiskFreeRate> riskFree = Map.of("TRY", new RiskFreeRate(bd("0.05"), "TCMB policy rate"));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, riskFree);

        EntityMetrics m = result.a();
        assertThat(m.periodReturn()).isEqualTo(bd("0.102437"));
        assertThat(m.volatility()).isEqualTo(bd("0.244304"));
        // D = 31 days (2026-02-28 to 2026-03-31): annualised = 1.102437^(365 / 31) - 1 = 2.152682, so
        // Sharpe = (2.152682 - 0.05) / 0.244304 = 8.6068.
        assertThat(m.sharpe()).isEqualTo(bd("8.6068"));
        assertThat(m.maxDrawdown()).isEqualTo(bd("-0.010000"));
        assertThat(m.bestDay()).isEqualTo(bd("0.020000"));
        assertThat(m.worstDay()).isEqualTo(bd("-0.010000"));
        assertThat(m.positiveDayRatio()).isEqualTo(bd("0.500000"));
        assertThat(result.riskFreeRate()).isEqualTo(bd("0.05"));
    }

    @Test
    void metrics_threeReturns_chainedFieldsOnly_partialWithMinimumSampleNote() {
        List<BigDecimal> returns = List.of(bd("0.10"), bd("-0.20"), bd("0.05"));
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, returns));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        EntityMetrics m = result.a();
        assertThat(m.periodReturn()).isEqualTo(bd("-0.076000"));
        assertThat(m.maxDrawdown()).isEqualTo(bd("-0.200000"));
        assertThat(m.volatility()).isNull();
        assertThat(m.sharpe()).isNull();
        assertThat(m.beta()).isNull();
        assertThat(m.bestDay()).isNull();
        assertThat(m.worstDay()).isNull();
        assertThat(m.positiveDayRatio()).isNull();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.notes()).contains("PORTFOLIO:1: fewer than 20 daily returns",
                "PORTFOLIO:2: fewer than 20 daily returns");
    }

    @Test
    void metrics_periodWindowExcludesReturnsOnOrBeforeItsStart_andZeroVolatilityMakesSharpeNull() {
        // 29 returns of 50 % dated up to 2026-02-28 (the 1M start, excluded) then 31 returns of 0.1 % in the window.
        List<BigDecimal> returns = concat(same(29, "0.5"), same(31, "0.001"));
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, returns));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        EntityMetrics m = result.a();
        assertThat(m.periodReturn()).isEqualTo(bd("0.031470"));
        assertThat(m.volatility()).isEqualTo(bd("0.000000"));
        assertThat(m.sharpe()).isNull();
        assertThat(m.maxDrawdown()).isEqualTo(bd("0.000000"));
        assertThat(m.bestDay()).isEqualTo(bd("0.001000"));
        assertThat(m.worstDay()).isEqualTo(bd("0.001000"));
        assertThat(m.positiveDayRatio()).isEqualTo(bd("1.000000"));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
    }

    @Test
    void metrics_sharpe_isAnnualisedOverCalendarTime_whenThePortfolioWasSoldOutAndBoughtBackInsideTheWindow() {
        // Held on 2026-03-01 .. 03-10, sold out, bought back for 03-21 .. 03-31: the 10 flat days have no entry, so
        // the 1M window (2026-02-28, 2026-03-31] holds n = 21 returns although it spans D = 31 calendar days. The
        // returns alternate +2 % / -1 % in date order, starting with +2 %: 11 rises and 10 falls.
        TreeMap<LocalDate, BigDecimal> map = new TreeMap<>();
        int index = 0;
        for (LocalDate day = LocalDate.parse("2026-03-01"); !day.isAfter(LocalDate.parse("2026-03-10"));
             day = day.plusDays(1)) {
            map.put(day, bd(index++ % 2 == 0 ? "0.02" : "-0.01"));
        }
        for (LocalDate day = LocalDate.parse("2026-03-21"); !day.isAfter(ANCHOR); day = day.plusDays(1)) {
            map.put(day, bd(index++ % 2 == 0 ? "0.02" : "-0.01"));
        }
        assertThat(map).hasSize(21);
        DailyReturnSeries soldOutAndBack = new DailyReturnSeries(true, LONG_AGO, map, AS_OF, List.of());
        EntitySeries a = portfolio(1, "TRY", soldOutAndBack);
        Map<String, RiskFreeRate> riskFree = Map.of("TRY", new RiskFreeRate(bd("0.05"), "test"));

        ComparisonMetricsResult result = metrics(a, a, ComparisonPeriod.M1, riskFree);

        EntityMetrics m = result.a();
        // Wealth = 1.02^11 x 0.99^10 = 1.124485. Sample variance = (11 x 0.0004 + 10 x 0.0001 - 21 x (0.12 / 21)^2)
        // / 20 = 0.000235714, so the volatility is sqrt(0.000235714) x sqrt(252) = 0.243721. Annualised over the
        // 31 calendar days: 1.124485^(365 / 31) - 1 = 2.980525, so
        // Sharpe = (2.980525 - 0.05) / 0.243721 = 12.0241. Over the 21 invested days (252 / 21 = 12) it would be
        // 1.124485^12 - 1 = 3.087389 and Sharpe = 12.4626, which overstates a book that was in cash for 10 days.
        assertThat(m.periodReturn()).isEqualTo(bd("0.124485"));
        assertThat(m.volatility()).isEqualTo(bd("0.243721"));
        assertThat(m.sharpe()).isEqualTo(bd("12.0241"));
    }

    // ---------------------------------------------------------------- metrics: coverage, gaps, risk-free

    @Test
    void metrics_historyShorterThanThePeriod_nullsTheChainedFieldsAndKeepsTheDistribution() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        // 2026-03-11 is after the 1Y start 2025-03-31, so the entity was not held for the whole window.
        DailyReturnSeries shortHistory = series(LocalDate.parse("2026-03-11"), returns);
        EntitySeries a = portfolio(1, "TRY", shortHistory);
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, returns));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.Y1, RF_TRY_ZERO);

        EntityMetrics m = result.a();
        assertThat(m.periodReturn()).isNull();
        assertThat(m.maxDrawdown()).isNull();
        assertThat(m.sharpe()).isNull();
        assertThat(m.volatility()).isEqualTo(bd("0.162869"));
        assertThat(m.bestDay()).isEqualTo(bd("0.010000"));
        assertThat(m.worstDay()).isEqualTo(bd("-0.010000"));
        assertThat(m.positiveDayRatio()).isEqualTo(bd("0.500000"));
        assertThat(result.b().periodReturn()).isEqualTo(bd("-0.001000"));
        assertThat(result.notes()).contains("PORTFOLIO:1: history shorter than 1Y");
        assertThat(result.notes()).doesNotContain("PORTFOLIO:2: history shorter than 1Y");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
    }

    @Test
    void metrics_historyStartingOnTheWindowStartIsCovered_oneDayLaterIsNot() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        // The 1M window starts on 2026-02-28 for the anchor 2026-03-31.
        EntitySeries onStart = portfolio(1, "TRY", series(LocalDate.parse("2026-02-28"), returns));
        EntitySeries dayAfter = portfolio(2, "TRY", series(LocalDate.parse("2026-03-01"), returns));

        ComparisonMetricsResult result = metrics(onStart, dayAfter, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.a().periodReturn()).isEqualTo(bd("-0.001000"));
        assertThat(result.b().periodReturn()).isNull();
        assertThat(result.notes()).contains("PORTFOLIO:2: history shorter than 1M");
        assertThat(result.notes()).doesNotContain("PORTFOLIO:1: history shorter than 1M");
    }

    @Test
    void metrics_oneUndefinedDay_nullsTheChainedFieldsButTheDistributionUsesTheDefinedReturns() {
        List<BigDecimal> returns = withNullAt(alt(20, "0.01", "-0.01"), 7);
        assertThat(returns).hasSize(21);
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        // B defines every one of A's 20 defined dates, so the correlation has its 20 common days.
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, alt(21, "0.01", "-0.01")));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        EntityMetrics m = result.a();
        assertThat(m.periodReturn()).isNull();
        assertThat(m.maxDrawdown()).isNull();
        assertThat(m.sharpe()).isNull();
        assertThat(m.volatility()).isEqualTo(bd("0.162869"));
        assertThat(m.bestDay()).isEqualTo(bd("0.010000"));
        assertThat(m.worstDay()).isEqualTo(bd("-0.010000"));
        assertThat(m.positiveDayRatio()).isEqualTo(bd("0.500000"));
        assertThat(result.notes()).containsExactly(
                "PORTFOLIO:1: 1 daily return(s) undefined in the window", BETA_NOTE);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
    }

    @Test
    void metrics_noRiskFreeRateForTheCurrency_sharpeNullButTheStatusStaysAvailable() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, returns));
        Map<String, RiskFreeRate> riskFree = Map.of("USD", new RiskFreeRate(bd("0.04"), "Fed"));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, riskFree);

        assertThat(result.a().sharpe()).isNull();
        assertThat(result.b().sharpe()).isNull();
        assertThat(result.a().periodReturn()).isEqualTo(bd("-0.001000"));
        assertThat(result.riskFreeRate()).isNull();
        assertThat(result.riskFreeSource()).isNull();
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.notes()).containsExactly(
                "no risk-free rate configured for TRY; Sharpe is null", BETA_NOTE);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void metrics_nullRiskFreeMap_isTreatedAsNothingConfigured() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));

        ComparisonMetricsResult result = metrics(a, a, ComparisonPeriod.M1, null);

        assertThat(result.a().sharpe()).isNull();
        assertThat(result.riskFreeRate()).isNull();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void metrics_seriesNotesArePrefixedWithTheRefAndEntityNotesComeFirstInEntityOrder() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY",
                series(LONG_AGO, returns, AS_OF, List.of("AKBNK has no close on 2026-03-30")));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, returns, AS_OF, List.of("1 holding(s) unpriced")));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.notes()).containsExactly(
                "PORTFOLIO:1: AKBNK has no close on 2026-03-30",
                "PORTFOLIO:2: 1 holding(s) unpriced",
                BETA_NOTE);
    }

    @Test
    void metrics_notesFollowEntityThenCurrencyRiskFreeCorrelationBetaOrder_andDeduplicate() {
        List<BigDecimal> returns = List.of(bd("0.10"), bd("-0.20"), bd("0.05"));
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "USD", series(LONG_AGO, returns));

        ComparisonMetricsResult mixed = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(mixed.notes()).containsExactly(
                "PORTFOLIO:1: fewer than 20 daily returns",
                "PORTFOLIO:2: fewer than 20 daily returns",
                MIXED_CURRENCY_NOTE,
                "no common currency; Sharpe is null",
                CORRELATION_NOTE,
                BETA_NOTE);

        ComparisonMetricsResult twice = metrics(a, a, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(twice.notes()).containsExactly(
                "PORTFOLIO:1: fewer than 20 daily returns", CORRELATION_NOTE, BETA_NOTE);
    }

    // ---------------------------------------------------------------- metrics: correlation

    @Test
    void metrics_correlation_ofASeriesAndItsDouble_isOne() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, doubled(returns)));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.correlation()).isEqualTo(bd("1.0000"));
    }

    @Test
    void metrics_correlation_ofUncorrelatedSeries_isZero() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(20, "0.02", "-0.01")));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, cycle(20, "0.01", "0", "0", "0.01")));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.correlation()).isEqualTo(bd("0.0000"));
        assertThat(result.notes()).doesNotContain(CORRELATION_NOTE);
    }

    @Test
    void metrics_correlation_withAConstantSide_isNullWithoutTheMinimumSampleNote() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(20, "0.02", "-0.01")));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, same(20, "0.01")));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.correlation()).isNull();
        assertThat(result.notes()).doesNotContain(CORRELATION_NOTE);
    }

    @Test
    void metrics_correlation_withOnlyNineteenCommonDays_isNullWithTheNote() {
        // Each side has 20 defined returns, but their undefined days differ, so only 19 dates have both.
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, withNullAt(alt(20, "0.02", "-0.01"), 3)));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, withNullAt(alt(20, "0.01", "-0.02"), 10)));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.a().volatility()).isNotNull();
        assertThat(result.b().volatility()).isNotNull();
        assertThat(result.correlation()).isNull();
        assertThat(result.notes()).contains(CORRELATION_NOTE);
    }

    @Test
    void metrics_correlation_usesTheDatesWhereBothSidesAreDefined() {
        // Both sides are undefined on one day; A is also undefined on two days that B defines. The 22 common days
        // are exactly proportional, which holds only when the returns are matched by date, not by position.
        List<BigDecimal> base = alt(24, "0.02", "-0.01");
        List<BigDecimal> a = withNullAt(base, 3);
        List<BigDecimal> b = doubled(withNullAt(base, 3));
        a.set(10, null);
        a.set(11, null);
        EntitySeries ea = portfolio(1, "TRY", series(LONG_AGO, a));
        EntitySeries eb = portfolio(2, "TRY", series(LONG_AGO, b));

        ComparisonMetricsResult result = metrics(ea, eb, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.correlation()).isEqualTo(bd("1.0000"));
    }

    // ---------------------------------------------------------------- metrics: better

    @Test
    void metrics_better_hasEveryKeyInOrder_lowerVolatilityWins_tiesAreNone_betaIsNone() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(20, "0.01", "-0.01")));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, alt(20, "0.02", "-0.01")));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        // B: return 0.102437, volatility 0.244304, drawdown -0.010000, best 0.02, worst -0.01, and with a zero rate
        // Sharpe = (1.102437^(365 / 31) - 1) / 0.244304 = 2.152682 / 0.244304 = 8.8115 (D = 31 days).
        assertThat(result.b().sharpe()).isEqualTo(bd("8.8115"));
        assertThat(result.better().keySet()).containsExactly("periodReturn", "volatility", "sharpe",
                "maxDrawdown", "beta", "bestDay", "worstDay", "positiveDayRatio");
        assertThat(result.better()).containsEntry("periodReturn", Side.B)
                .containsEntry("volatility", Side.A)
                .containsEntry("sharpe", Side.B)
                .containsEntry("maxDrawdown", Side.B)
                .containsEntry("beta", Side.NONE)
                .containsEntry("bestDay", Side.B)
                .containsEntry("worstDay", Side.NONE)
                .containsEntry("positiveDayRatio", Side.NONE);
    }

    @Test
    void metrics_better_cannotBeChangedThroughTheAccessor_andKeepsTheWireOrder() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(20, "0.01", "-0.01")));
        ComparisonMetricsResult result = metrics(a, a, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThatThrownBy(() -> result.better().put("periodReturn", Side.A))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.better().put("extra", Side.A))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.better().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(result.better().keySet()).containsExactly("periodReturn", "volatility", "sharpe", "maxDrawdown",
                "beta", "bestDay", "worstDay", "positiveDayRatio");
    }

    @Test
    void metrics_better_aSideWithoutAValueGivesNone_andMirroredSidesSwapTheWinner() {
        List<BigDecimal> three = List.of(bd("0.10"), bd("-0.20"), bd("0.05"));
        EntitySeries shortSide = portfolio(1, "TRY", series(LONG_AGO, three));
        EntitySeries fullSide = portfolio(2, "TRY", series(LONG_AGO, alt(20, "0.01", "-0.01")));

        ComparisonMetricsResult result = metrics(shortSide, fullSide, ComparisonPeriod.M1, RF_TRY_ZERO);

        // A: return -0.076, drawdown -0.2, no volatility, sharpe, best, worst or ratio.
        assertThat(result.better()).containsEntry("periodReturn", Side.B)
                .containsEntry("volatility", Side.NONE)
                .containsEntry("sharpe", Side.NONE)
                .containsEntry("maxDrawdown", Side.B)
                .containsEntry("beta", Side.NONE)
                .containsEntry("bestDay", Side.NONE)
                .containsEntry("worstDay", Side.NONE)
                .containsEntry("positiveDayRatio", Side.NONE);

        ComparisonMetricsResult mirrored = metrics(fullSide, shortSide, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(mirrored.better()).containsEntry("periodReturn", Side.A)
                .containsEntry("maxDrawdown", Side.A);
    }

    @Test
    void metrics_better_comparesTheRoundedWireValues() {
        // Both series differ by far less than one wire unit (0.000001), so they tie once rounded.
        List<BigDecimal> first = alt(20, "0.010000001", "-0.01");
        List<BigDecimal> second = alt(20, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, first));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, second));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.a().periodReturn()).isEqualTo(result.b().periodReturn());
        assertThat(result.better()).containsEntry("periodReturn", Side.NONE)
                .containsEntry("volatility", Side.NONE)
                .containsEntry("bestDay", Side.NONE);
    }

    // ---------------------------------------------------------------- metrics: not-computed entities

    @Test
    void metrics_benchmarkEntity_hasNoValues_andAPortfolioPlusBenchmarkIsPartial() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(20, "0.01", "-0.01")));

        ComparisonMetricsResult result = metrics(a, bist(), ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.b().ref()).isEqualTo("BENCHMARK:BIST100");
        assertThat(result.b().label()).isEqualTo("BIST100");
        assertAllNull(result.b());
        assertThat(result.a().periodReturn()).isEqualTo(bd("-0.001000"));
        assertThat(result.correlation()).isNull();
        assertThat(result.better().values()).containsOnly(Side.NONE);
        assertThat(result.better()).hasSize(8);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.notes()).containsExactly(
                "BENCHMARK:BIST100: no benchmark series has an approved source (UI2-Q8)", BETA_NOTE);
    }

    @Test
    void metrics_twoBenchmarks_areUnavailableWithoutCurrencyAndUseTheClockForAsOf() {
        EntitySeries other = EntitySeries.benchmark(ComparableRef.parse("BENCHMARK:SP500"));

        ComparisonMetricsResult result = metrics(bist(), other, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertAllNull(result.a());
        assertAllNull(result.b());
        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.currency()).isNull();
        assertThat(result.riskFreeRate()).isNull();
        assertThat(result.riskFreeSource()).isNull();
        assertThat(result.asOf()).isEqualTo(NOW);
        assertThat(result.notes()).containsExactly(
                "BENCHMARK:BIST100: no benchmark series has an approved source (UI2-Q8)",
                "BENCHMARK:SP500: no benchmark series has an approved source (UI2-Q8)",
                BETA_NOTE);
    }

    @Test
    void metrics_mixedCurrencyAllEntity_isUnavailableWithItsNote() {
        EntitySeries all = forced(ComparableRef.ALL, "Toplam portföy", null, AnalyticsStatus.UNAVAILABLE,
                "portfolios use different base currencies; no FX conversion");
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, alt(20, "0.01", "-0.01")));

        ComparisonMetricsResult result = metrics(all, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.a().ref()).isEqualTo("ALL");
        assertThat(result.a().label()).isEqualTo("Toplam portföy");
        assertAllNull(result.a());
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.notes()).contains("portfolios use different base currencies; no FX conversion");
    }

    // ---------------------------------------------------------------- metrics: currency

    @Test
    void metrics_currency_isTheCommonBaseOfTheEntities() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, returns));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.notes()).doesNotContain(MIXED_CURRENCY_NOTE);
    }

    @Test
    void metrics_currency_differingBases_isNullWithNotes_andSharpeIsNull() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "USD", series(LONG_AGO, returns));
        Map<String, RiskFreeRate> riskFree = Map.of(
                "TRY", new RiskFreeRate(bd("0.4"), "TCMB"), "USD", new RiskFreeRate(bd("0.04"), "Fed"));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, riskFree);

        assertThat(result.currency()).isNull();
        assertThat(result.a().sharpe()).isNull();
        assertThat(result.b().sharpe()).isNull();
        assertThat(result.riskFreeRate()).isNull();
        assertThat(result.riskFreeSource()).isNull();
        assertThat(result.notes()).containsExactly(
                MIXED_CURRENCY_NOTE, "no common currency; Sharpe is null", BETA_NOTE);
        assertThat(result.a().periodReturn()).isEqualTo(bd("-0.001000"));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    // ---------------------------------------------------------------- metrics: status and asOf

    @Test
    void metrics_status_followsTheResponseRules() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries available = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries empty = portfolio(2, "TRY", neverHeld());
        EntitySeries partial = portfolio(3, "TRY", series(LONG_AGO, List.of(bd("0.10"), bd("-0.20"))));
        EntitySeries unavailable = bist();
        EntitySeries noPortfolios = forced(ComparableRef.ALL, "Toplam portföy", null, AnalyticsStatus.EMPTY,
                "no portfolios");
        ComparisonPeriod period = ComparisonPeriod.M1;

        assertThat(metrics(empty, empty, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(metrics(noPortfolios, empty, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(metrics(available, available, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(metrics(unavailable, unavailable, period, RF_TRY_ZERO).status())
                .isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(metrics(unavailable, empty, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(metrics(partial, partial, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(metrics(partial, unavailable, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(metrics(available, empty, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(metrics(available, unavailable, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(metrics(available, partial, period, RF_TRY_ZERO).status()).isEqualTo(AnalyticsStatus.PARTIAL);
    }

    @Test
    void metrics_neverHeldEntity_hasNoValuesAndNoMetricNotes() {
        EntitySeries empty = portfolio(1, "TRY", neverHeld());

        ComparisonMetricsResult result = metrics(empty, empty, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertAllNull(result.a());
        assertThat(result.correlation()).isNull();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.notes()).containsExactly(BETA_NOTE);
    }

    @Test
    void metrics_allReturnsUndefined_everyValueIsNullAndTheStatusIsUnavailableWithoutAnException() {
        List<BigDecimal> allUndefined = new ArrayList<>(Arrays.asList(new BigDecimal[25]));
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, allUndefined));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, allUndefined));

        ComparisonMetricsResult result = metrics(a, b, ComparisonPeriod.M1, RF_TRY_ZERO);

        assertAllNull(result.a());
        assertAllNull(result.b());
        assertThat(result.correlation()).isNull();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.better().values()).containsOnly(Side.NONE);
        assertThat(result.notes()).contains(
                "PORTFOLIO:1: 25 daily return(s) undefined in the window",
                "PORTFOLIO:1: fewer than 20 daily returns");

        RiskReturnResult riskReturn = calculator.riskReturn(List.of(a, b), ComparisonPeriod.M1, ANCHOR, NOW);
        assertThat(riskReturn.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(riskReturn.points()).allSatisfy(p -> {
            assertThat(p.volatility()).isNull();
            assertThat(p.periodReturn()).isNull();
        });

        ReturnsHeatmapResult heatmap = calculator.heatmap(List.of(a, b), List.of(ReturnWindow.W1, ReturnWindow.M1),
                ANCHOR, NOW);
        assertThat(heatmap.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(heatmap.rows()).allSatisfy(r -> assertThat(r.values()).containsOnlyNulls());

        CorrelationMatrixResult matrix = calculator.correlation(List.of(a, b), ANCHOR, NOW);
        assertThat(matrix.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(matrix.matrix()).containsExactly(row(null, null), row(null, null));
    }

    @Test
    void metrics_asOf_isTheNewestSeriesAsOfAmongTheComputedEntities() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries older = portfolio(1, "TRY", series(LONG_AGO, returns, AS_OF, List.of()));
        EntitySeries newer = portfolio(2, "TRY", series(LONG_AGO, returns, AS_OF_LATER, List.of()));

        assertThat(metrics(older, newer, ComparisonPeriod.M1, RF_TRY_ZERO).asOf()).isEqualTo(AS_OF_LATER);
        assertThat(metrics(newer, older, ComparisonPeriod.M1, RF_TRY_ZERO).asOf()).isEqualTo(AS_OF_LATER);
        assertThat(metrics(older, bist(), ComparisonPeriod.M1, RF_TRY_ZERO).asOf()).isEqualTo(AS_OF);
    }

    @Test
    void metrics_asOf_skipsAnEntityWithoutAnObservation_andFallsBackToTheClockWhenNoneHasOne() {
        List<BigDecimal> returns = alt(20, "0.01", "-0.01");
        EntitySeries unobserved = portfolio(1, "TRY", series(LONG_AGO, returns, null, List.of()));
        EntitySeries observed = portfolio(2, "TRY", series(LONG_AGO, returns, AS_OF, List.of()));

        assertThat(metrics(unobserved, observed, ComparisonPeriod.M1, RF_TRY_ZERO).asOf()).isEqualTo(AS_OF);
        assertThat(metrics(observed, unobserved, ComparisonPeriod.M1, RF_TRY_ZERO).asOf()).isEqualTo(AS_OF);
        assertThat(metrics(unobserved, unobserved, ComparisonPeriod.M1, RF_TRY_ZERO).asOf()).isEqualTo(NOW);
        assertThat(calculator.correlation(List.of(unobserved, observed), ANCHOR, NOW).asOf()).isEqualTo(AS_OF);
        assertThat(calculator.riskReturn(List.of(unobserved), ComparisonPeriod.M1, ANCHOR, NOW).asOf())
                .isEqualTo(NOW);
        assertThat(calculator.heatmap(List.of(unobserved, observed), List.of(ReturnWindow.D1), ANCHOR, NOW).asOf())
                .isEqualTo(AS_OF);
    }

    // ---------------------------------------------------------------- correlation matrix

    @Test
    void matrix_twoEntities_haveAUnitDiagonalAndSymmetricCorrelations() {
        List<BigDecimal> returns = alt(25, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, doubled(returns)));

        CorrelationMatrixResult result = calculator.correlation(List.of(a, b), ANCHOR, NOW);

        assertThat(result.labels()).containsExactly("P1", "P2");
        assertThat(result.matrix()).containsExactly(row("1.0000", "1.0000"), row("1.0000", "1.0000"));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(AS_OF);
        assertThat(result.notes()).isEmpty();
    }

    @Test
    void matrix_negativeAndZeroCorrelations_areComputedPerPair() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(20, "0.02", "-0.01")));
        EntitySeries inverse = portfolio(2, "TRY", series(LONG_AGO, alt(20, "-0.02", "0.01")));
        EntitySeries unrelated = portfolio(3, "TRY", series(LONG_AGO, cycle(20, "0.01", "0", "0", "0.01")));

        CorrelationMatrixResult result = calculator.correlation(List.of(a, inverse, unrelated), ANCHOR, NOW);

        assertThat(result.matrix()).containsExactly(
                row("1.0000", "-1.0000", "0.0000"),
                row("-1.0000", "1.0000", "0.0000"),
                row("0.0000", "0.0000", "1.0000"));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void matrix_anEntityWithFewerThanTwentyReturns_getsANullRowAndColumn() {
        List<BigDecimal> returns = alt(25, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, doubled(returns)));
        EntitySeries shortOne = portfolio(3, "TRY", series(LONG_AGO, alt(10, "0.01", "-0.01")));

        CorrelationMatrixResult result = calculator.correlation(List.of(a, b, shortOne), ANCHOR, NOW);

        assertThat(result.matrix()).containsExactly(
                row("1.0000", "1.0000", null),
                row("1.0000", "1.0000", null),
                row(null, null, null));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.notes()).containsExactly("PORTFOLIO:3: fewer than 20 daily returns", CORRELATION_NOTE);
    }

    @Test
    void matrix_onlyShortEntities_areUnavailable() {
        EntitySeries shortOne = portfolio(1, "TRY", series(LONG_AGO, alt(10, "0.01", "-0.01")));
        EntitySeries shortTwo = portfolio(2, "TRY", series(LONG_AGO, alt(10, "0.01", "-0.01")));

        CorrelationMatrixResult result = calculator.correlation(List.of(shortOne, shortTwo), ANCHOR, NOW);

        assertThat(result.matrix()).containsExactly(row(null, null), row(null, null));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
    }

    @Test
    void matrix_aConstantSeries_hasANullDiagonalAndNullCorrelations_andNoMinimumSampleNote() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(25, "0.01", "-0.01")));
        EntitySeries constant = portfolio(2, "TRY", series(LONG_AGO, same(25, "0.001")));

        CorrelationMatrixResult result = calculator.correlation(List.of(a, constant), ANCHOR, NOW);

        assertThat(result.matrix()).containsExactly(row("1.0000", null), row(null, null));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.notes()).isEmpty();
    }

    @Test
    void matrix_usesTheOneYearWindowOnly() {
        // 30 returns on or before 2025-03-31 (the 1Y start, excluded) plus 19 inside the window: 19 < 20.
        TreeMap<LocalDate, BigDecimal> map = new TreeMap<>();
        for (int i = 0; i < 30; i++) {
            map.put(LocalDate.parse("2025-03-31").minusDays(i), bd(i % 2 == 0 ? "0.01" : "-0.01"));
        }
        for (int i = 0; i < 19; i++) {
            map.put(ANCHOR.minusDays(i), bd(i % 2 == 0 ? "0.01" : "-0.01"));
        }
        EntitySeries justShort = portfolio(1, "TRY", new DailyReturnSeries(true, LONG_AGO, map, AS_OF, List.of()));

        CorrelationMatrixResult result = calculator.correlation(List.of(justShort), ANCHOR, NOW);

        assertThat(result.matrix()).containsExactly(row((String) null));
        assertThat(result.notes()).containsExactly("PORTFOLIO:1: fewer than 20 daily returns");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
    }

    @Test
    void matrix_duplicateRefs_correlatePerfectlyWithEachOther() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(25, "0.02", "-0.01")));

        CorrelationMatrixResult result = calculator.correlation(List.of(a, a), ANCHOR, NOW);

        assertThat(result.matrix()).containsExactly(row("1.0000", "1.0000"), row("1.0000", "1.0000"));
        assertThat(result.labels()).containsExactly("P1", "P1");
    }

    @Test
    void matrix_benchmarkAndNeverHeldEntities_getNullRowsAndColumns() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(25, "0.01", "-0.01")));

        CorrelationMatrixResult withBenchmark = calculator.correlation(List.of(a, bist()), ANCHOR, NOW);

        assertThat(withBenchmark.labels()).containsExactly("P1", "BIST100");
        assertThat(withBenchmark.matrix()).containsExactly(row("1.0000", null), row(null, null));
        assertThat(withBenchmark.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(withBenchmark.currency()).isEqualTo("TRY");
        assertThat(withBenchmark.notes())
                .containsExactly("BENCHMARK:BIST100: no benchmark series has an approved source (UI2-Q8)");

        EntitySeries empty = portfolio(2, "TRY", neverHeld());
        CorrelationMatrixResult withEmpty = calculator.correlation(List.of(a, empty), ANCHOR, NOW);

        assertThat(withEmpty.matrix()).containsExactly(row("1.0000", null), row(null, null));
        assertThat(withEmpty.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(withEmpty.notes()).isEmpty();
    }

    @Test
    void matrix_status_followsTheResponseRulesOverItsCells() {
        EntitySeries empty = portfolio(1, "TRY", neverHeld());
        EntitySeries noPortfolios = forced(ComparableRef.ALL, "Toplam portföy", null, AnalyticsStatus.EMPTY,
                "no portfolios");

        CorrelationMatrixResult allEmpty = calculator.correlation(List.of(empty, noPortfolios), ANCHOR, NOW);

        assertThat(allEmpty.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(allEmpty.matrix()).containsExactly(row(null, null), row(null, null));
        assertThat(allEmpty.asOf()).isEqualTo(AS_OF);

        CorrelationMatrixResult onlyBenchmarks = calculator.correlation(List.of(bist()), ANCHOR, NOW);

        assertThat(onlyBenchmarks.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(onlyBenchmarks.asOf()).isEqualTo(NOW);
        assertThat(onlyBenchmarks.currency()).isNull();
    }

    @Test
    void matrix_mixedCurrencies_haveNoCurrencyAndANote() {
        List<BigDecimal> returns = alt(25, "0.01", "-0.01");
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, returns));
        EntitySeries b = portfolio(2, "USD", series(LONG_AGO, returns));

        CorrelationMatrixResult result = calculator.correlation(List.of(a, b), ANCHOR, NOW);

        assertThat(result.currency()).isNull();
        assertThat(result.notes()).containsExactly(MIXED_CURRENCY_NOTE);
        assertThat(result.matrix()).containsExactly(row("1.0000", "1.0000"), row("1.0000", "1.0000"));
    }

    // ---------------------------------------------------------------- risk-return

    @Test
    void riskReturn_oneRoundedPointPerEntityInOrder_withPartialStatusForMissingValues() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, alt(20, "0.01", "-0.01")));
        EntitySeries b = portfolio(2, "TRY", series(LONG_AGO, List.of(bd("0.10"), bd("-0.20"), bd("0.05"))));

        RiskReturnResult result = calculator.riskReturn(List.of(a, b, bist()), ComparisonPeriod.M1, ANCHOR, NOW);

        assertThat(result.points()).containsExactly(
                new RiskReturnResult.Point("PORTFOLIO:1", "P1", bd("0.162869"), bd("-0.001000")),
                new RiskReturnResult.Point("PORTFOLIO:2", "P2", null, bd("-0.076000")),
                new RiskReturnResult.Point("BENCHMARK:BIST100", "BIST100", null, null));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(AS_OF);
        assertThat(result.notes()).containsExactly(
                "PORTFOLIO:2: fewer than 20 daily returns",
                "BENCHMARK:BIST100: no benchmark series has an approved source (UI2-Q8)");
    }

    @Test
    void riskReturn_historyShorterThanThePeriod_nullsTheReturnButKeepsTheVolatility() {
        EntitySeries a = portfolio(1, "TRY", series(LocalDate.parse("2026-03-11"), alt(20, "0.01", "-0.01")));

        RiskReturnResult result = calculator.riskReturn(List.of(a), ComparisonPeriod.Y1, ANCHOR, NOW);

        assertThat(result.points()).containsExactly(
                new RiskReturnResult.Point("PORTFOLIO:1", "P1", bd("0.162869"), null));
        assertThat(result.notes()).containsExactly("PORTFOLIO:1: history shorter than 1Y");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
    }

    @Test
    void riskReturn_statusAndCurrency_followTheResponseRules() {
        EntitySeries good = portfolio(1, "TRY", series(LONG_AGO, alt(20, "0.01", "-0.01")));
        EntitySeries usd = portfolio(2, "USD", series(LONG_AGO, alt(20, "0.01", "-0.01")));
        EntitySeries empty = portfolio(3, "TRY", neverHeld());
        ComparisonPeriod period = ComparisonPeriod.M1;

        assertThat(calculator.riskReturn(List.of(good, good), period, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(calculator.riskReturn(List.of(empty), period, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(calculator.riskReturn(List.of(bist()), period, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(calculator.riskReturn(List.of(good, empty), period, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.PARTIAL);

        RiskReturnResult mixed = calculator.riskReturn(List.of(good, usd), period, ANCHOR, NOW);

        assertThat(mixed.currency()).isNull();
        assertThat(mixed.notes()).containsExactly(MIXED_CURRENCY_NOTE);
        assertThat(mixed.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    // ---------------------------------------------------------------- heatmap

    @Test
    void heatmap_valuesFollowTheCoverageAndUndefinedRules_andTheWindowsAreEchoed() {
        // 40 daily returns of 0.1 % (2026-02-20 .. 2026-03-31), held since 2026-02-14: covers 1D, 1W and 1M only.
        EntitySeries covered = portfolio(1, "TRY", series(LocalDate.parse("2026-02-14"), same(40, "0.001")));
        // The same, with 2026-03-28 undefined: it sits in the 1W, 1M and 3M windows but not in the 1D window.
        List<BigDecimal> gap = same(40, "0.001");
        gap.set(40 - 1 - 3, null);
        EntitySeries withGap = portfolio(2, "TRY", series(LocalDate.parse("2026-02-14"), gap));
        EntitySeries neverHeld = portfolio(3, "TRY", neverHeld());
        List<ReturnWindow> windows = List.of(ReturnWindow.D1, ReturnWindow.W1, ReturnWindow.M1, ReturnWindow.M3);

        ReturnsHeatmapResult result = calculator.heatmap(List.of(covered, withGap, neverHeld), windows, ANCHOR, NOW);

        assertThat(result.windows()).containsExactly("1D", "1W", "1M", "3M");
        assertThat(result.rows()).hasSize(3);
        assertThat(result.rows().get(0).ref()).isEqualTo("PORTFOLIO:1");
        assertThat(result.rows().get(0).label()).isEqualTo("P1");
        assertThat(result.rows().get(0).values()).containsExactly(
                bd("0.001000"), bd("0.007021"), bd("0.031470"), null);
        assertThat(result.rows().get(1).ref()).isEqualTo("PORTFOLIO:2");
        assertThat(result.rows().get(1).values()).containsExactly(bd("0.001000"), null, null, null);
        assertThat(result.rows().get(2).ref()).isEqualTo("PORTFOLIO:3");
        assertThat(result.rows().get(2).values()).containsExactly(null, null, null, null);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(AS_OF);
        assertThat(result.notes()).containsExactly(
                "PORTFOLIO:1: history shorter than 3M",
                "PORTFOLIO:2: 1 daily return(s) undefined in the 1W window",
                "PORTFOLIO:2: 1 daily return(s) undefined in the 1M window",
                "PORTFOLIO:2: history shorter than 3M",
                "PORTFOLIO:2: 1 daily return(s) undefined in the 3M window");
    }

    @Test
    void heatmap_longHistory_coversEveryWindow_andYearToDateStartsOnTheLastDayOfThePreviousYear() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, same(40, "0.001")));
        List<ReturnWindow> windows = List.of(ReturnWindow.D1, ReturnWindow.W1, ReturnWindow.M1, ReturnWindow.M3,
                ReturnWindow.M6, ReturnWindow.Y1, ReturnWindow.YTD);

        ReturnsHeatmapResult result = calculator.heatmap(List.of(a), windows, ANCHOR, NOW);

        assertThat(result.windows()).containsExactly("1D", "1W", "1M", "3M", "6M", "1Y", "YTD");
        assertThat(result.rows().get(0).values()).containsExactly(
                bd("0.001000"), bd("0.007021"), bd("0.031470"),
                bd("0.040790"), bd("0.040790"), bd("0.040790"), bd("0.040790"));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.notes()).isEmpty();
    }

    @Test
    void heatmap_statusFollowsTheResponseRulesOverItsCells() {
        EntitySeries covered = portfolio(1, "TRY", series(LocalDate.parse("2026-02-14"), same(40, "0.001")));
        EntitySeries neverHeld = portfolio(2, "TRY", neverHeld());
        List<ReturnWindow> shortWindows = List.of(ReturnWindow.D1, ReturnWindow.W1, ReturnWindow.M1);
        List<ReturnWindow> longWindows = List.of(ReturnWindow.M3, ReturnWindow.M6);

        assertThat(calculator.heatmap(List.of(covered), shortWindows, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(calculator.heatmap(List.of(covered), longWindows, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(calculator.heatmap(List.of(covered), List.of(ReturnWindow.D1, ReturnWindow.M3), ANCHOR, NOW)
                .status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(calculator.heatmap(List.of(neverHeld), shortWindows, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(calculator.heatmap(List.of(covered, neverHeld), shortWindows, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(calculator.heatmap(List.of(bist()), shortWindows, ANCHOR, NOW).status())
                .isEqualTo(AnalyticsStatus.UNAVAILABLE);
    }

    @Test
    void heatmap_emptyAndBenchmarkRows_haveNullValues_andTheBenchmarkRowCarriesItsNote() {
        EntitySeries neverHeld = portfolio(1, "TRY", neverHeld());

        ReturnsHeatmapResult result = calculator.heatmap(List.of(neverHeld, bist()),
                List.of(ReturnWindow.D1, ReturnWindow.W1), ANCHOR, NOW);

        assertThat(result.rows()).hasSize(2);
        assertThat(result.rows().get(0).values()).containsExactly(null, null);
        assertThat(result.rows().get(1).ref()).isEqualTo("BENCHMARK:BIST100");
        assertThat(result.rows().get(1).label()).isEqualTo("BIST100");
        assertThat(result.rows().get(1).values()).containsExactly(null, null);
        assertThat(result.notes())
                .containsExactly("BENCHMARK:BIST100: no benchmark series has an approved source (UI2-Q8)");
        // An empty row counts as empty, a benchmark row as unavailable: with no available cell the status is
        // UNAVAILABLE.
        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
    }

    @Test
    void heatmap_mixedCurrencies_haveNoCurrencyAndANote() {
        EntitySeries a = portfolio(1, "TRY", series(LONG_AGO, same(40, "0.001")));
        EntitySeries b = portfolio(2, "USD", series(LONG_AGO, same(40, "0.001")));

        ReturnsHeatmapResult result = calculator.heatmap(List.of(a, b), List.of(ReturnWindow.D1), ANCHOR, NOW);

        assertThat(result.currency()).isNull();
        assertThat(result.notes()).containsExactly(MIXED_CURRENCY_NOTE);
        assertThat(result.rows().get(1).values()).containsExactly(bd("0.001000"));
    }
}

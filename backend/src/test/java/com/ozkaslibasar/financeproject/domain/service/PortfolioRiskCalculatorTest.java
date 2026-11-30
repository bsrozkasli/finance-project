package com.ozkaslibasar.financeproject.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.ozkaslibasar.financeproject.domain.model.EarningsEvent;
import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import com.ozkaslibasar.financeproject.domain.model.PortfolioHolding;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.AssetInfo;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.model.risk.AlertAction;
import com.ozkaslibasar.financeproject.domain.model.risk.AlertSeverity;
import com.ozkaslibasar.financeproject.domain.model.risk.PortfolioRuleViolationException;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceDirection;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceItem;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceResult;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlert;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlertCode;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlertsResult;
import com.ozkaslibasar.financeproject.domain.model.risk.SkippedRule;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelItem;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelType;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelsResult;
import com.ozkaslibasar.financeproject.domain.model.risk.StopStatus;
import com.ozkaslibasar.financeproject.domain.model.risk.StoredStopLevel;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeight;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeightsResult;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioLedgerLockPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import com.ozkaslibasar.financeproject.domain.service.PortfolioRiskCalculator.PortfolioStops;
import com.ozkaslibasar.financeproject.domain.service.PortfolioRiskCalculator.StopLossCounts;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PortfolioRiskCalculatorTest {

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final Instant OBSERVED = Instant.parse("2026-11-27T21:00:00Z");
    private static final Instant LATER = Instant.parse("2026-11-28T21:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);
    private static final LocalDate D1126 = LocalDate.of(2026, 11, 26);
    private static final LocalDate D1127 = LocalDate.of(2026, 11, 27);
    private static final String CASH_NOTE = "cash is not modelled by the ledger";
    private static final String Q6_NOTE = "risk score awaits owner confirmation (UI2-Q6)";
    private static final String REBALANCE_CASH_NOTE =
            "cash is not modelled by the ledger; holding gaps are measured within the invested part";

    private final PortfolioLedgerService ledger =
            new PortfolioLedgerService(mock(PortfolioTransactionPort.class), mock(PortfolioLedgerLockPort.class));
    private final PortfolioAnalyticsCalculator analytics = new PortfolioAnalyticsCalculator(ledger);
    private final PortfolioRiskCalculator risk = new PortfolioRiskCalculator(analytics);

    // ---------------------------------------------------------------- helpers

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static void assertNum(BigDecimal actual, String expected) {
        assertThat(actual).isNotNull();
        assertThat(actual).isEqualByComparingTo(expected);
    }

    /** A position: the close is null for a holding without any price history. */
    private record Pos(String symbol, String qty, String cost, String close, String currency, Instant observed) {

        static Pos of(String symbol, String qty, String cost, String close) {
            return new Pos(symbol, qty, cost, close, "TRY", OBSERVED);
        }

        /** Worth {@code value} with cost equal to value, so its pnl is zero. */
        static Pos worth(String symbol, String value) {
            return of(symbol, "1", value, value);
        }

        static Pos unpriced(String symbol) {
            return new Pos(symbol, "1", "100", null, "TRY", OBSERVED);
        }

        Pos in(String ccy) {
            return new Pos(symbol, qty, cost, close, ccy, observed);
        }

        Pos at(Instant when) {
            return new Pos(symbol, qty, cost, close, currency, when);
        }
    }

    private PortfolioSnapshot snapshotOf(Pos... positions) {
        return snapshotIn("TRY", positions);
    }

    private PortfolioSnapshot snapshotIn(String base, Pos... positions) {
        List<PortfolioHolding> holdings = new ArrayList<>();
        Map<String, PriceSeries> series = new HashMap<>();
        for (Pos p : positions) {
            BigDecimal qty = bd(p.qty());
            BigDecimal avg = qty.signum() > 0
                    ? bd(p.cost()).divide(qty, 4, java.math.RoundingMode.HALF_UP) : BigDecimal.ZERO;
            holdings.add(new PortfolioHolding(1L, p.symbol(), PortfolioAssetType.US_STOCK, qty, avg, bd(p.cost()),
                    BigDecimal.ZERO, p.currency()));
            if (p.close() != null) {
                TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
                closes.put(D1126, bd(p.close()));
                closes.put(D1127, bd(p.close()));
                series.put(p.symbol(), new PriceSeries(p.symbol(), p.currency(), closes, p.observed()));
            }
        }
        return analytics.snapshot(base, holdings, series, NOW);
    }

    /** H1..H5, each worth 100 (weight 0.2), zero pnl. */
    private PortfolioSnapshot five() {
        return snapshotOf(Pos.worth("H1", "100"), Pos.worth("H2", "100"), Pos.worth("H3", "100"),
                Pos.worth("H4", "100"), Pos.worth("H5", "100"));
    }

    private static PortfolioStops stops(PortfolioSnapshot snapshot, StoredStopLevel... levels) {
        return new PortfolioStops(1L, "Ana Portföy", "TRY", snapshot, List.of(levels));
    }

    private static StoredStopLevel sl(String symbol, String stopLoss) {
        return new StoredStopLevel(1L, symbol, bd(stopLoss), null);
    }

    private static StoredStopLevel tp(String symbol, String takeProfit) {
        return new StoredStopLevel(1L, symbol, null, bd(takeProfit));
    }

    private static StoredStopLevel both(String symbol, String stopLoss, String takeProfit) {
        return new StoredStopLevel(1L, symbol, bd(stopLoss), bd(takeProfit));
    }

    /** Every holding in its own sector, so no sector rule can fire by accident. */
    private static Map<String, AssetInfo> distinctSectors(PortfolioSnapshot snapshot) {
        Map<String, AssetInfo> info = new HashMap<>();
        snapshot.holdings().forEach(h -> info.put(h.symbol(), new AssetInfo(h.symbol() + " Inc", "Sektör " + h.symbol())));
        return info;
    }

    private RiskAlertsResult alerts(PortfolioSnapshot snapshot, Map<String, AssetInfo> info,
                                    List<EarningsEvent> earnings, StoredStopLevel... levels) {
        return risk.riskAlerts(stops(snapshot, levels), info, earnings, null, TODAY);
    }

    private RiskAlertsResult alerts(PortfolioSnapshot snapshot, StoredStopLevel... levels) {
        return alerts(snapshot, distinctSectors(snapshot), List.of(), levels);
    }

    private static List<RiskAlert> byCode(RiskAlertsResult result, RiskAlertCode code) {
        return result.items().stream().filter(a -> a.code() == code).toList();
    }

    private static EarningsEvent earnings(String symbol, String date) {
        return new EarningsEvent(symbol, date, null, null, null, null, null);
    }

    private static SkippedRule skipped(String symbol, RiskAlertCode rule, String reason) {
        return new SkippedRule(symbol, rule, reason);
    }

    private static TargetWeight tw(String key, String weight) {
        return new TargetWeight(key, weight == null ? null : bd(weight));
    }

    private StopLevelItem onlyStopItem(String close, StoredStopLevel level) {
        StopLevelsResult result = risk.stopLevels(List.of(stops(snapshotOf(Pos.of("AAA", "1", "50", close)), level)), NOW);
        assertThat(result.items()).hasSize(1);
        return result.items().get(0);
    }

    // ------------------------------------------------- stop distances and buckets

    @ParameterizedTest
    @CsvSource({
            "90, 0.1, SAFE",
            "93, 0.07, SAFE",
            "95, 0.05, NEAR",
            "97, 0.03, NEAR",
            "98, 0.02, AT_RISK",
            "99.99, 0.0001, AT_RISK",
            "100, 0, BREACHED",
            "105, -0.05, BREACHED"
    })
    void stopLossDistanceAndBucketAtPrice100(String level, String distance, StopStatus status) {
        StopLevelItem item = onlyStopItem("100", sl("AAA", level));

        assertThat(item.type()).isEqualTo(StopLevelType.STOP_LOSS);
        assertNum(item.price(), "100");
        assertNum(item.level(), level);
        assertNum(item.distance(), distance);
        assertThat(item.status()).isEqualTo(status);
    }

    @ParameterizedTest
    @CsvSource({
            "110, 0.1, SAFE",
            "107, 0.07, SAFE",
            "105, 0.05, NEAR",
            "103, 0.03, NEAR",
            "102, 0.02, AT_RISK",
            "100, 0, BREACHED",
            "90, -0.1, BREACHED"
    })
    void takeProfitDistanceIsInvertedAndAReachedLevelIsBreached(String level, String distance, StopStatus status) {
        StopLevelItem item = onlyStopItem("100", tp("AAA", level));

        assertThat(item.type()).isEqualTo(StopLevelType.TAKE_PROFIT);
        assertNum(item.distance(), distance);
        assertThat(item.status()).isEqualTo(status);
    }

    @Test
    void stopLossAndTakeProfitUseOppositeSignsAtTheSamePrice() {
        StopLevelsResult result = risk.stopLevels(
                List.of(stops(snapshotOf(Pos.of("AAA", "1", "50", "120")), both("AAA", "90", "110"))), NOW);

        StopLevelItem loss = result.items().stream().filter(i -> i.type() == StopLevelType.STOP_LOSS).findFirst().orElseThrow();
        StopLevelItem profit = result.items().stream().filter(i -> i.type() == StopLevelType.TAKE_PROFIT).findFirst().orElseThrow();
        assertNum(loss.distance(), "0.25");
        assertThat(loss.status()).isEqualTo(StopStatus.SAFE);
        assertNum(profit.distance(), "-0.083333");
        assertThat(profit.status()).isEqualTo(StopStatus.BREACHED);
    }

    @Test
    void distancesAreRoundedHalfUpToScaleSix() {
        assertNum(onlyStopItem("3", sl("AAA", "2")).distance(), "0.333333");
        assertNum(onlyStopItem("3", tp("AAA", "4")).distance(), "0.333333");
        assertNum(onlyStopItem("7", sl("AAA", "6")).distance(), "0.142857");
        assertThat(onlyStopItem("3", sl("AAA", "2")).distance().scale()).isEqualTo(6);
    }

    @Test
    void holdingWithoutAnySeriesIsNotAvailableWithNullDistance() {
        StopLevelsResult result = risk.stopLevels(List.of(stops(snapshotOf(Pos.unpriced("AAA")), sl("AAA", "90"))), NOW);

        StopLevelItem item = result.items().get(0);
        assertThat(item.price()).isNull();
        assertThat(item.distance()).isNull();
        assertThat(item.status()).isEqualTo(StopStatus.NA);
        assertNum(item.level(), "90");
    }

    @Test
    void holdingWithAnEmptySeriesIsNotAvailable() {
        PortfolioHolding holding = new PortfolioHolding(1L, "AAA", PortfolioAssetType.US_STOCK, bd("1"), bd("100"),
                bd("100"), BigDecimal.ZERO, "TRY");
        PortfolioSnapshot snapshot = analytics.snapshot("TRY", List.of(holding),
                Map.of("AAA", new PriceSeries("AAA", "TRY", new TreeMap<>(), null)), NOW);

        StopLevelItem item = risk.stopLevels(List.of(stops(snapshot, sl("AAA", "90"))), NOW).items().get(0);

        assertThat(item.price()).isNull();
        assertThat(item.status()).isEqualTo(StopStatus.NA);
    }

    @Test
    void holdingWithANonPositiveCloseIsNotAvailable() {
        StopLevelItem item = onlyStopItem("0", sl("AAA", "90"));

        assertThat(item.price()).isNull();
        assertThat(item.distance()).isNull();
        assertThat(item.status()).isEqualTo(StopStatus.NA);
    }

    @Test
    void holdingInAnotherCurrencyIsStillPricedForStopsAndGetsANote() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.of("TOYO", "1", "50", "100").in("EUR"));
        assertThat(snapshot.holdings().get(0).price()).isNull(); // S1 leaves it unpriced: no FX

        StopLevelsResult result = risk.stopLevels(List.of(stops(snapshot, sl("TOYO", "98"))), NOW);

        StopLevelItem item = result.items().get(0);
        assertNum(item.price(), "100");
        assertNum(item.distance(), "0.02");
        assertThat(item.status()).isEqualTo(StopStatus.AT_RISK);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.notes()).containsExactly("TOYO: levels are in EUR");
        assertThat(result.currency()).isEqualTo("TRY");
    }

    // ------------------------------------------------------------- stop items

    @Test
    void oneRowWithBothLevelsYieldsTwoItemsAndTiesPutStopLossFirst() {
        StopLevelsResult result = risk.stopLevels(
                List.of(stops(snapshotOf(Pos.of("AAA", "1", "50", "100")), both("AAA", "90", "110"))), NOW);

        assertThat(result.items()).extracting(StopLevelItem::type)
                .containsExactly(StopLevelType.STOP_LOSS, StopLevelType.TAKE_PROFIT);
        assertThat(result.items()).allSatisfy(item -> {
            assertThat(item.portfolioId()).isEqualTo(1L);
            assertThat(item.portfolioName()).isEqualTo("Ana Portföy");
            assertThat(item.symbol()).isEqualTo("AAA");
        });
        assertNum(result.items().get(0).level(), "90");
        assertNum(result.items().get(1).level(), "110");
    }

    @Test
    void itemsAreOrderedByDistanceNullsLastThenSymbolThenType() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.of("AAA", "1", "50", "100"), Pos.of("BBB", "1", "50", "100"),
                Pos.unpriced("AAB"), Pos.unpriced("CCC"), Pos.of("DDD", "1", "50", "50"),
                Pos.of("ZZZ", "1", "50", "100"));

        StopLevelsResult result = risk.stopLevels(List.of(stops(snapshot,
                both("AAA", "90", "110"), both("BBB", "98", "105"), sl("CCC", "10"), sl("DDD", "50"),
                sl("ZZZ", "90"), sl("AAB", "10"))), NOW);

        assertThat(result.items()).extracting(i -> i.symbol() + ":" + i.type())
                .containsExactly("DDD:STOP_LOSS", "BBB:STOP_LOSS", "BBB:TAKE_PROFIT", "AAA:STOP_LOSS",
                        "AAA:TAKE_PROFIT", "ZZZ:STOP_LOSS", "AAB:STOP_LOSS", "CCC:STOP_LOSS");
        assertThat(result.items()).extracting(StopLevelItem::distance)
                .usingElementComparator(java.util.Comparator.nullsLast(java.util.Comparator.<BigDecimal>naturalOrder()))
                .containsExactly(bd("0"), bd("0.02"), bd("0.05"), bd("0.1"), bd("0.1"), bd("0.1"), null, null);
    }

    @Test
    void storedLevelOfAClosedPositionIsIgnoredWithANote() {
        StopLevelsResult result = risk.stopLevels(List.of(stops(snapshotOf(Pos.of("AAA", "1", "50", "100")),
                sl("GONE", "90"), sl("AAA", "90"))), NOW);

        assertThat(result.items()).extracting(StopLevelItem::symbol).containsExactly("AAA");
        assertThat(result.notes()).containsExactly("GONE: position closed; stored levels ignored");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void onlyClosedPositionLevelsGiveAnEmptyResultWithTheNote() {
        StopLevelsResult result = risk.stopLevels(List.of(stops(snapshotOf(Pos.of("AAA", "1", "50", "100")),
                sl("GONE", "90"))), NOW);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
        assertThat(result.notes()).containsExactly("GONE: position closed; stored levels ignored");
    }

    @Test
    void noStoredLevelsIsEmptyWithThresholdsCurrencyAndNowAsOf() {
        StopLevelsResult result = risk.stopLevels(List.of(stops(snapshotOf(Pos.of("AAA", "1", "50", "100")))), NOW);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(NOW);
        assertThat(result.notes()).isEmpty();
        assertNum(result.atRiskThreshold(), "0.03");
        assertNum(result.nearThreshold(), "0.07");
    }

    @Test
    void statusIsAvailablePartialOrUnavailableByPricedItems() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.of("AAA", "1", "50", "100"), Pos.unpriced("BBB"));

        StopLevelsResult available = risk.stopLevels(List.of(stops(snapshot, sl("AAA", "90"))), NOW);
        StopLevelsResult partial = risk.stopLevels(List.of(stops(snapshot, sl("AAA", "90"), sl("BBB", "90"))), NOW);
        StopLevelsResult unavailable = risk.stopLevels(List.of(stops(snapshot, sl("BBB", "90"))), NOW);

        assertThat(available.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(partial.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(unavailable.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
    }

    @Test
    void asOfIsTheNewestObservationAmongTheSeriesUsed() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.of("AAA", "1", "50", "100").at(OBSERVED),
                Pos.of("BBB", "1", "50", "100").at(LATER), Pos.of("CCC", "1", "50", "100").at(NOW));

        StopLevelsResult onlyAaa = risk.stopLevels(List.of(stops(snapshot, sl("AAA", "90"))), NOW);
        StopLevelsResult aaaAndBbb = risk.stopLevels(List.of(stops(snapshot, sl("AAA", "90"), sl("BBB", "90"))), NOW);

        assertThat(onlyAaa.asOf()).isEqualTo(OBSERVED);
        assertThat(aaaAndBbb.asOf()).isEqualTo(LATER);
    }

    @Test
    void severalPortfoliosAreMergedOrderedAndShareACurrency() {
        PortfolioSnapshot first = snapshotOf(Pos.of("AAA", "1", "50", "100"));
        PortfolioSnapshot second = snapshotOf(Pos.of("BBB", "1", "50", "100"), Pos.of("AAA", "1", "50", "100"));
        PortfolioStops one = new PortfolioStops(1L, "Ana", "TRY", first, List.of(sl("AAA", "90"), sl("GONE", "1")));
        PortfolioStops two = new PortfolioStops(2L, "İkinci", "TRY", second,
                List.of(new StoredStopLevel(2L, "BBB", bd("98"), null), new StoredStopLevel(2L, "GONE", bd("1"), null)));

        StopLevelsResult result = risk.stopLevels(List.of(one, two), NOW);

        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.items()).extracting(i -> i.portfolioId() + ":" + i.portfolioName() + ":" + i.symbol())
                .containsExactly("2:İkinci:BBB", "1:Ana:AAA");
        assertThat(result.notes()).containsExactly("GONE: position closed; stored levels ignored");
    }

    @Test
    void differentBaseCurrenciesGiveANullCurrencyAndANote() {
        PortfolioStops tryPortfolio = new PortfolioStops(1L, "Ana", "TRY",
                snapshotOf(Pos.of("AAA", "1", "50", "100")), List.of(sl("AAA", "90")));
        PortfolioStops usdPortfolio = new PortfolioStops(2L, "Dolar", "USD",
                snapshotIn("USD", Pos.of("BBB", "1", "50", "100").in("USD")),
                List.of(new StoredStopLevel(2L, "BBB", bd("98"), null)));

        StopLevelsResult result = risk.stopLevels(List.of(tryPortfolio, usdPortfolio), NOW);

        assertThat(result.currency()).isNull();
        assertThat(result.notes()).containsExactly("portfolios use different base currencies");
        assertThat(result.items()).hasSize(2);
    }

    @Test
    void noPortfoliosIsEmptyWithoutACurrency() {
        StopLevelsResult result = risk.stopLevels(List.of(), NOW);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
        assertThat(result.currency()).isNull();
        assertThat(result.asOf()).isEqualTo(NOW);
    }

    @Test
    void itemLimitCutsItemsButKeepsStatusAndNotes() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.of("AAA", "1", "50", "100"), Pos.unpriced("BBB"));
        StopLevelsResult full = risk.stopLevels(List.of(stops(snapshot, sl("AAA", "90"), sl("BBB", "90"),
                sl("GONE", "90"))), NOW);

        StopLevelsResult cut = full.withItemLimit(1);

        assertThat(full.items()).hasSize(2);
        assertThat(cut.items()).extracting(StopLevelItem::symbol).containsExactly("AAA");
        assertThat(cut.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(cut.notes()).isEqualTo(full.notes());
        assertThat(full.withItemLimit(50).items()).hasSize(2);
    }

    @Test
    void stopLossCountsCoverBreachedAndNotEvaluableStopLossesOnly() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.of("AAA", "1", "50", "100"), Pos.of("BBB", "1", "50", "100"),
                Pos.unpriced("CCC"), Pos.of("DDD", "1", "50", "100"), Pos.unpriced("EEE"));

        StopLossCounts counts = risk.stopLossCounts(stops(snapshot,
                sl("AAA", "100"), sl("BBB", "90"), sl("CCC", "90"), tp("DDD", "90"), tp("EEE", "90"), sl("GONE", "1")));

        assertThat(counts.breached()).isEqualTo(1);
        assertThat(counts.unevaluable()).isEqualTo(1);
    }

    @Test
    void stopLossCountsAreZeroWithoutLevels() {
        StopLossCounts counts = risk.stopLossCounts(stops(five()));

        assertThat(counts.breached()).isZero();
        assertThat(counts.unevaluable()).isZero();
    }

    // ------------------------------------------------------- stop level writes

    @Test
    void validateStopLevelRequiresAtLeastOneLevel() {
        assertThatThrownBy(() -> risk.validateStopLevel(1L, "H1", null, null, five()))
                .isInstanceOf(PortfolioRuleViolationException.class)
                .hasMessage("at least one level is required");
    }

    @ParameterizedTest
    @CsvSource({"0, ", "-1, ", ", 0", ", -5", "90, 0", "0.0000001, "})
    void validateStopLevelRequiresPositiveLevels(String stopLoss, String takeProfit) {
        BigDecimal loss = stopLoss == null || stopLoss.isBlank() ? null : bd(stopLoss);
        BigDecimal profit = takeProfit == null || takeProfit.isBlank() ? null : bd(takeProfit);

        assertThatThrownBy(() -> risk.validateStopLevel(1L, "H1", loss, profit, five()))
                .isInstanceOf(PortfolioRuleViolationException.class)
                .hasMessage("levels must be positive");
    }

    @Test
    void validateStopLevelRequiresAnOpenPositionAndNormalizesTheSymbolFirst() {
        assertThatThrownBy(() -> risk.validateStopLevel(1L, " zzz ", bd("5"), null, five()))
                .isInstanceOf(PortfolioRuleViolationException.class)
                .hasMessage("no open position for ZZZ");
    }

    @Test
    void validateStopLevelChecksLevelsBeforeThePosition() {
        assertThatThrownBy(() -> risk.validateStopLevel(1L, "ZZZ", null, null, five()))
                .hasMessage("at least one level is required");
        assertThatThrownBy(() -> risk.validateStopLevel(1L, "ZZZ", bd("0"), null, five()))
                .hasMessage("levels must be positive");
    }

    @Test
    void validateStopLevelReturnsTheNormalizedRowWithScaleSixLevels() {
        StoredStopLevel stored = risk.validateStopLevel(7L, " h1 ", bd("90.1234567"), null, five());

        assertThat(stored.portfolioId()).isEqualTo(7L);
        assertThat(stored.symbol()).isEqualTo("H1");
        assertThat(stored.stopLoss()).isEqualTo(bd("90.123457"));
        assertThat(stored.takeProfit()).isNull();
    }

    @Test
    void primaryStopItemIsTheStopLossWhenSetOtherwiseTheTakeProfit() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.of("AAA", "1", "50", "100"));

        StopLevelItem withLoss = risk.primaryStopItem(stops(snapshot, both("AAA", "98", "99")), "AAA");
        StopLevelItem onlyProfit = risk.primaryStopItem(stops(snapshot, tp("AAA", "110")), "aaa");

        assertThat(withLoss.type()).isEqualTo(StopLevelType.STOP_LOSS);
        assertNum(withLoss.level(), "98");
        assertThat(onlyProfit.type()).isEqualTo(StopLevelType.TAKE_PROFIT);
        assertNum(onlyProfit.distance(), "0.1");
        assertThatThrownBy(() -> risk.primaryStopItem(stops(snapshot, sl("AAA", "90")), "BBB"))
                .isInstanceOf(java.util.NoSuchElementException.class);
    }

    // ---------------------------------------------------------- alert: stops

    @Test
    void stopBreachedFiresAtTheLevelAndBelowIt() {
        for (String level : List.of("100", "105")) {
            RiskAlertsResult result = alerts(five(), sl("H1", level));

            assertThat(result.items()).hasSize(1);
            RiskAlert alert = result.items().get(0);
            assertThat(alert.code()).isEqualTo(RiskAlertCode.STOP_BREACHED);
            assertThat(alert.severity()).isEqualTo(AlertSeverity.CRITICAL);
            assertThat(alert.title()).isEqualTo("Stop seviyesi aşıldı");
            assertThat(alert.message()).isEqualTo("H1 fiyatı zarar durdur seviyesinin altında.");
            assertThat(alert.symbol()).isEqualTo("H1");
            assertNum(alert.limit(), "0");
            assertThat(alert.action()).isEqualTo(AlertAction.VIEW_STOP);
        }
        assertNum(alerts(five(), sl("H1", "100")).items().get(0).observed(), "0");
        assertNum(alerts(five(), sl("H1", "105")).items().get(0).observed(), "-0.05");
    }

    @Test
    void stopAtRiskFiresJustUnderThreeAndNotAtExactlyThree() {
        RiskAlertsResult two = alerts(five(), sl("H1", "98"));
        RiskAlertsResult justUnder = alerts(five(), sl("H1", "97.01"));
        RiskAlertsResult exactly = alerts(five(), sl("H1", "97"));

        RiskAlert alert = two.items().get(0);
        assertThat(two.items()).hasSize(1);
        assertThat(alert.code()).isEqualTo(RiskAlertCode.STOP_AT_RISK);
        assertThat(alert.severity()).isEqualTo(AlertSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("Stop seviyesine çok yakın");
        assertThat(alert.message()).isEqualTo("H1 zarar durdur seviyesine %2.0 uzaklıkta.");
        assertThat(alert.symbol()).isEqualTo("H1");
        assertNum(alert.observed(), "0.02");
        assertNum(alert.limit(), "0.03");
        assertThat(alert.action()).isEqualTo(AlertAction.VIEW_STOP);
        assertThat(justUnder.items()).extracting(RiskAlert::code).containsExactly(RiskAlertCode.STOP_AT_RISK);
        assertThat(justUnder.items().get(0).message()).isEqualTo("H1 zarar durdur seviyesine %3.0 uzaklıkta.");
        assertThat(exactly.items()).isEmpty();
        assertThat(alerts(five(), sl("H1", "95")).items()).isEmpty();
        assertThat(alerts(five(), sl("H1", "90")).items()).isEmpty();
    }

    @Test
    void takeProfitLevelsNeverRaiseAnAlert() {
        assertThat(alerts(five(), tp("H1", "90")).items()).isEmpty();
        assertThat(alerts(five(), tp("H1", "100")).items()).isEmpty();
        assertThat(alerts(five(), tp("H1", "102")).items()).isEmpty();
    }

    @Test
    void storedLevelsOfClosedPositionsRaiseNothingAndAreNotSkipped() {
        RiskAlertsResult result = alerts(five(), sl("GONE", "100"));

        assertThat(result.items()).isEmpty();
        assertThat(result.skipped()).extracting(SkippedRule::symbol).containsOnlyNulls();
    }

    // ----------------------------------------------------- alert: concentration

    @Test
    void holdingConcentrationFiresJustOverTwentyFivePercentAndNotAtExactlyTwentyFive() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.worth("H1", "2501"), Pos.worth("H2", "2499"),
                Pos.worth("H3", "2500"), Pos.worth("H4", "2500"));

        RiskAlertsResult result = alerts(snapshot);

        assertThat(result.items()).hasSize(1);
        RiskAlert alert = result.items().get(0);
        assertThat(alert.code()).isEqualTo(RiskAlertCode.HOLDING_CONCENTRATION);
        assertThat(alert.severity()).isEqualTo(AlertSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("Tek varlık yoğunlaşması");
        assertThat(alert.message()).isEqualTo("H1 portföyün %25.0 kadarını oluşturuyor (sınır %25.0).");
        assertThat(alert.symbol()).isEqualTo("H1");
        assertNum(alert.observed(), "0.2501");
        assertNum(alert.limit(), "0.25");
        assertThat(alert.action()).isEqualTo(AlertAction.REVIEW);
    }

    @Test
    void holdingConcentrationMessageShowsTheWeightWithOneDecimal() {
        RiskAlertsResult result = alerts(snapshotOf(Pos.worth("H1", "6000"), Pos.worth("H2", "4000")));

        assertThat(byCode(result, RiskAlertCode.HOLDING_CONCENTRATION)).extracting(RiskAlert::message)
                .containsExactly("H1 portföyün %60.0 kadarını oluşturuyor (sınır %25.0).",
                        "H2 portföyün %40.0 kadarını oluşturuyor (sınır %25.0).");
    }

    @Test
    void sectorConcentrationFiresJustOverFortyFivePercent() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.worth("T1", "2300"), Pos.worth("T2", "2250"),
                Pos.worth("O1", "2000"), Pos.worth("O2", "2000"), Pos.worth("O3", "1450"));
        Map<String, AssetInfo> info = Map.of("T1", new AssetInfo("T1", "Teknoloji"), "T2", new AssetInfo("T2", "Teknoloji"),
                "O1", new AssetInfo("O1", "Enerji"), "O2", new AssetInfo("O2", "Finans"),
                "O3", new AssetInfo("O3", "Sağlık"));

        RiskAlertsResult result = alerts(snapshot, info, List.of());

        assertThat(result.items()).hasSize(1);
        RiskAlert alert = result.items().get(0);
        assertThat(alert.code()).isEqualTo(RiskAlertCode.SECTOR_CONCENTRATION);
        assertThat(alert.severity()).isEqualTo(AlertSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("Sektör yoğunlaşması");
        assertThat(alert.message()).isEqualTo("Teknoloji sektörü portföyün %45.5 kadarını oluşturuyor (sınır %45.0).");
        assertThat(alert.symbol()).isNull();
        assertNum(alert.observed(), "0.455");
        assertNum(alert.limit(), "0.45");
        assertThat(alert.action()).isEqualTo(AlertAction.REVIEW);
    }

    @Test
    void sectorConcentrationDoesNotFireAtExactlyFortyFivePercent() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.worth("T1", "2300"), Pos.worth("T2", "2200"),
                Pos.worth("O1", "2000"), Pos.worth("O2", "2000"), Pos.worth("O3", "1500"));
        Map<String, AssetInfo> info = Map.of("T1", new AssetInfo("T1", "Teknoloji"), "T2", new AssetInfo("T2", "Teknoloji"),
                "O1", new AssetInfo("O1", "Enerji"), "O2", new AssetInfo("O2", "Finans"),
                "O3", new AssetInfo("O3", "Sağlık"));

        assertThat(alerts(snapshot, info, List.of()).items()).isEmpty();
    }

    @Test
    void unclassifiedSectorNeverFiresAndEachHoldingWithoutSectorIsSkipped() {
        PortfolioSnapshot snapshot = five();

        RiskAlertsResult noInfo = alerts(snapshot, Map.of(), List.of());
        RiskAlertsResult blankSector = alerts(snapshot, Map.of("H1", new AssetInfo("H1", " ")), List.of());

        assertThat(noInfo.items()).isEmpty();
        assertThat(noInfo.skipped().stream().filter(s -> s.rule() == RiskAlertCode.SECTOR_CONCENTRATION).toList())
                .containsExactly(skipped("H1", RiskAlertCode.SECTOR_CONCENTRATION, "no sector"),
                        skipped("H2", RiskAlertCode.SECTOR_CONCENTRATION, "no sector"),
                        skipped("H3", RiskAlertCode.SECTOR_CONCENTRATION, "no sector"),
                        skipped("H4", RiskAlertCode.SECTOR_CONCENTRATION, "no sector"),
                        skipped("H5", RiskAlertCode.SECTOR_CONCENTRATION, "no sector"));
        assertThat(blankSector.items()).isEmpty();
    }

    // ------------------------------------------------------------ alert: loss

    private PortfolioSnapshot withH1Close(String close) {
        return snapshotOf(Pos.of("H1", "10", "1000", close), Pos.of("H2", "10", "1000", "100"),
                Pos.of("H3", "10", "1000", "100"), Pos.of("H4", "10", "1000", "100"),
                Pos.of("H5", "10", "1000", "100"));
    }

    @Test
    void deepLossFiresBelowMinusTwentyPercent() {
        RiskAlertsResult result = alerts(withH1Close("78.6"));

        assertThat(result.items()).hasSize(1);
        RiskAlert alert = result.items().get(0);
        assertThat(alert.code()).isEqualTo(RiskAlertCode.DEEP_LOSS);
        assertThat(alert.severity()).isEqualTo(AlertSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("Derin zarar");
        assertThat(alert.message()).isEqualTo("H1 maliyetine göre %-21.4 zararda (sınır %-20.0).");
        assertThat(alert.symbol()).isEqualTo("H1");
        assertNum(alert.observed(), "-0.214");
        assertNum(alert.limit(), "-0.2");
        assertThat(alert.action()).isEqualTo(AlertAction.REVIEW);
    }

    @Test
    void deepLossFiresJustOverAndNotAtExactlyMinusTwentyPercent() {
        assertThat(alerts(withH1Close("80")).items()).isEmpty();
        RiskAlertsResult justOver = alerts(withH1Close("79.99"));

        assertThat(justOver.items()).extracting(RiskAlert::code).containsExactly(RiskAlertCode.DEEP_LOSS);
        assertNum(justOver.items().get(0).observed(), "-0.2001");
    }

    // ------------------------------------------------------- alert: earnings

    @Test
    void upcomingEarningsFireForDatesFromTodayThroughSevenDaysAhead() {
        List<EarningsEvent> events = List.of(
                earnings("H1", "2026-11-30"), earnings("h2", "2026-12-07"), earnings("H3", "2026-12-08"),
                earnings("H4", "2026-11-29"), earnings("H5", "soon"), earnings("ZZZ", "2026-12-01"),
                earnings("H1", "2026-12-03"), earnings(null, "2026-12-01"), earnings("H3", null));

        RiskAlertsResult result = alerts(five(), distinctSectors(five()), events);

        assertThat(result.items()).extracting(RiskAlert::symbol).containsExactly("H1", "H2");
        RiskAlert alert = result.items().get(0);
        assertThat(alert.code()).isEqualTo(RiskAlertCode.UPCOMING_EARNINGS);
        assertThat(alert.severity()).isEqualTo(AlertSeverity.INFO);
        assertThat(alert.title()).isEqualTo("Yaklaşan bilanço");
        assertThat(alert.message()).isEqualTo("H1 2026-11-30 tarihinde finansal sonuç açıklayacak.");
        assertThat(alert.observed()).isNull();
        assertThat(alert.limit()).isNull();
        assertThat(alert.action()).isEqualTo(AlertAction.VIEW_CALENDAR);
        assertThat(result.items().get(1).message()).isEqualTo("H2 2026-12-07 tarihinde finansal sonuç açıklayacak.");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    // ---------------------------------------------------------- alert: skipped

    @Test
    void healthyPortfolioStillReportsTheAlwaysSkippedRules() {
        RiskAlertsResult result = alerts(five());

        assertThat(result.items()).isEmpty();
        assertThat(result.skipped()).containsExactly(
                skipped(null, RiskAlertCode.HIGH_BETA, "no benchmark series has an approved source (UI2-Q8)"),
                skipped(null, RiskAlertCode.LOW_CASH, "cash is not modelled by the ledger"),
                skipped(null, RiskAlertCode.IDLE_CASH, "cash is not modelled by the ledger"));
    }

    @Test
    void unpricedHoldingSkipsLossStopAndConcentrationRulesWithReasons() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.unpriced("H1"), Pos.worth("H2", "100"), Pos.worth("H3", "100"),
                Pos.worth("H4", "100"), Pos.worth("H5", "100"));

        RiskAlertsResult result = alerts(snapshot, sl("H1", "90"), tp("H2", "90"));

        assertThat(snapshot.value()).isNull();
        assertThat(result.items()).isEmpty();
        assertThat(result.skipped()).containsExactly(
                skipped("H1", RiskAlertCode.STOP_BREACHED, "no price"),
                skipped(null, RiskAlertCode.HOLDING_CONCENTRATION, "portfolio not fully priced"),
                skipped(null, RiskAlertCode.SECTOR_CONCENTRATION, "portfolio not fully priced"),
                skipped("H1", RiskAlertCode.DEEP_LOSS, "no price"),
                skipped(null, RiskAlertCode.HIGH_BETA, "no benchmark series has an approved source (UI2-Q8)"),
                skipped(null, RiskAlertCode.LOW_CASH, "cash is not modelled by the ledger"),
                skipped(null, RiskAlertCode.IDLE_CASH, "cash is not modelled by the ledger"));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
    }

    @Test
    void unpricedHoldingWithoutAStopLossHasNoStopSkipEntry() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.unpriced("H1"), Pos.worth("H2", "100"));

        RiskAlertsResult result = alerts(snapshot, tp("H1", "90"));

        assertThat(result.skipped()).extracting(SkippedRule::rule)
                .doesNotContain(RiskAlertCode.STOP_BREACHED, RiskAlertCode.STOP_AT_RISK);
        assertThat(alerts(snapshot).skipped()).extracting(SkippedRule::rule)
                .doesNotContain(RiskAlertCode.STOP_BREACHED);
    }

    @Test
    void holdingInAnotherCurrencyStillRaisesItsStopAlertButSkipsDeepLoss() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.worth("H1", "100").in("EUR"), Pos.worth("H2", "100"));

        RiskAlertsResult result = alerts(snapshot, sl("H1", "100"));

        assertThat(result.items()).extracting(RiskAlert::code).containsExactly(RiskAlertCode.STOP_BREACHED);
        assertThat(result.skipped()).extracting(s -> s.rule() + ":" + s.symbol()).contains("DEEP_LOSS:H1")
                .doesNotContain("STOP_BREACHED:H1");
    }

    @Test
    void pricedHoldingWithZeroCostBasisSkipsDeepLossForLackOfACostBasis() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.of("H1", "1", "0", "100"), Pos.worth("H2", "100"));

        RiskAlertsResult result = alerts(snapshot);

        assertThat(result.skipped()).contains(skipped("H1", RiskAlertCode.DEEP_LOSS, "no cost basis"));
    }

    @Test
    void failedEarningsFetchIsSkippedAndDowngradesAvailableToPartial() {
        PortfolioSnapshot snapshot = five();

        RiskAlertsResult result = risk.riskAlerts(stops(snapshot), distinctSectors(snapshot), null, null, TODAY);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.skipped()).containsExactly(
                skipped(null, RiskAlertCode.HIGH_BETA, "no benchmark series has an approved source (UI2-Q8)"),
                skipped(null, RiskAlertCode.LOW_CASH, "cash is not modelled by the ledger"),
                skipped(null, RiskAlertCode.IDLE_CASH, "cash is not modelled by the ledger"),
                skipped(null, RiskAlertCode.UPCOMING_EARNINGS, "earnings calendar unavailable"));
    }

    // --------------------------------------------------------- alert: the list

    private PortfolioSnapshot mixedPortfolio() {
        return snapshotOf(Pos.of("H1", "10", "1000", "100"), Pos.of("H2", "10", "1000", "70"),
                Pos.of("H3", "10", "1000", "100"), Pos.of("H4", "10", "1000", "100"),
                Pos.of("H5", "10", "1000", "100"));
    }

    @Test
    void alertsAreOrderedBySeverityThenCodeThenSymbol() {
        PortfolioSnapshot snapshot = mixedPortfolio();

        RiskAlertsResult result = alerts(snapshot, distinctSectors(snapshot), List.of(earnings("H3", "2026-11-30")),
                sl("H1", "100"), sl("H2", "68.6"));

        assertThat(result.items()).extracting(a -> a.severity() + ":" + a.code() + ":" + a.symbol())
                .containsExactly("CRITICAL:STOP_BREACHED:H1", "WARNING:STOP_AT_RISK:H2", "WARNING:DEEP_LOSS:H2",
                        "INFO:UPCOMING_EARNINGS:H3");
        assertNum(result.items().get(1).observed(), "0.02");
        assertNum(result.items().get(2).observed(), "-0.3");
    }

    @Test
    void severityFilterShrinksItemsButNotCounts() {
        PortfolioSnapshot snapshot = mixedPortfolio();
        PortfolioStops input = stops(snapshot, sl("H1", "100"), sl("H2", "68.6"));
        List<EarningsEvent> events = List.of(earnings("H3", "2026-11-30"));

        RiskAlertsResult all = risk.riskAlerts(input, distinctSectors(snapshot), events, null, TODAY);
        RiskAlertsResult warnings = risk.riskAlerts(input, distinctSectors(snapshot), events, AlertSeverity.WARNING, TODAY);
        RiskAlertsResult infos = risk.riskAlerts(input, distinctSectors(snapshot), events, AlertSeverity.INFO, TODAY);

        assertThat(all.items()).hasSize(4);
        assertThat(warnings.items()).extracting(RiskAlert::code)
                .containsExactly(RiskAlertCode.STOP_AT_RISK, RiskAlertCode.DEEP_LOSS);
        assertThat(infos.items()).extracting(RiskAlert::code).containsExactly(RiskAlertCode.UPCOMING_EARNINGS);
        for (RiskAlertsResult result : List.of(all, warnings, infos)) {
            assertThat(result.counts()).isEqualTo(new RiskAlertsResult.Counts(1, 2, 1));
        }
    }

    @Test
    void sectorAndHoldingConcentrationOrderByCodeAndTiesByObservedThenMessage() {
        PortfolioSnapshot two = snapshotOf(Pos.worth("H1", "6000"), Pos.worth("H2", "4000"));
        RiskAlertsResult heavy = alerts(two, Map.of("H1", new AssetInfo("H1", "Teknoloji"),
                "H2", new AssetInfo("H2", "Enerji")), List.of());
        PortfolioSnapshot four = snapshotOf(Pos.worth("H1", "2300"), Pos.worth("H2", "2300"), Pos.worth("H3", "2300"),
                Pos.worth("H4", "2300"), Pos.worth("H5", "800"));
        RiskAlertsResult tied = alerts(four, Map.of("H1", new AssetInfo("H1", "Teknoloji"),
                "H2", new AssetInfo("H2", "Teknoloji"), "H3", new AssetInfo("H3", "Enerji"),
                "H4", new AssetInfo("H4", "Enerji"), "H5", new AssetInfo("H5", "Finans")), List.of());

        assertThat(heavy.items()).extracting(a -> a.code() + ":" + a.symbol())
                .containsExactly("HOLDING_CONCENTRATION:H1", "HOLDING_CONCENTRATION:H2", "SECTOR_CONCENTRATION:null");
        assertThat(tied.items()).extracting(RiskAlert::message).containsExactly(
                "Enerji sektörü portföyün %46.0 kadarını oluşturuyor (sınır %45.0).",
                "Teknoloji sektörü portföyün %46.0 kadarını oluşturuyor (sınır %45.0).");
    }

    @Test
    void policyScoreAndNotesFollowTheContract() {
        RiskAlertsResult result = alerts(five());

        assertThat(result.policyVersion()).isEqualTo("s2-default-2026-11-30");
        assertThat(result.riskScore()).isNull();
        assertThat(result.riskLevel()).isNull();
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(OBSERVED);
        assertThat(result.notes()).containsExactly(CASH_NOTE, Q6_NOTE);
        assertThat(result.counts()).isEqualTo(new RiskAlertsResult.Counts(0, 0, 0));
    }

    @Test
    void snapshotNotesAreCarriedOverBeforeTheScoreNote() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.unpriced("H1"), Pos.worth("H2", "100"));

        RiskAlertsResult result = alerts(snapshot);

        assertThat(result.notes()).containsExactly("H1: no price history", CASH_NOTE, Q6_NOTE);
    }

    @Test
    void statusFollowsTheSnapshotAndEarningsFailureOnlyDowngradesAvailable() {
        PortfolioSnapshot partial = snapshotOf(Pos.unpriced("H1"), Pos.worth("H2", "100"));
        PortfolioSnapshot unavailable = snapshotOf(Pos.unpriced("H1"), Pos.unpriced("H2"));

        assertThat(alerts(five()).status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(alerts(partial).status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(alerts(unavailable).status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(risk.riskAlerts(stops(partial), Map.of(), null, null, TODAY).status())
                .isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(risk.riskAlerts(stops(unavailable), Map.of(), null, null, TODAY).status())
                .isEqualTo(AnalyticsStatus.UNAVAILABLE);
    }

    @Test
    void noOpenHoldingsIsEmptyWithNoItemsNoSkippedAndZeroCounts() {
        PortfolioSnapshot snapshot = snapshotOf();

        RiskAlertsResult result = risk.riskAlerts(stops(snapshot, sl("GONE", "10")), Map.of(),
                null, AlertSeverity.CRITICAL, TODAY);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
        assertThat(result.skipped()).isEmpty();
        assertThat(result.counts()).isEqualTo(new RiskAlertsResult.Counts(0, 0, 0));
        assertThat(result.policyVersion()).isEqualTo("s2-default-2026-11-30");
        assertThat(result.riskScore()).isNull();
        assertThat(result.riskLevel()).isNull();
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(NOW);
        assertThat(result.notes()).containsExactly(CASH_NOTE, Q6_NOTE);
    }

    // --------------------------------------------------------- default targets

    @Test
    void defaultTargetsGiveEqualWeightsOfNinetyFivePercentAndFivePercentCash() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.worth("C", "100"), Pos.worth("A", "100"), Pos.worth("B", "100"));

        List<TargetWeight> targets = risk.defaultTargets(snapshot);

        assertThat(targets).extracting(TargetWeight::key).containsExactly("A", "B", "C", "CASH");
        assertThat(targets.subList(0, 3)).extracting(TargetWeight::weight)
                .allSatisfy(w -> assertThat(w).isEqualTo(bd("0.316667")));
        assertThat(targets.get(3).weight()).isEqualTo(bd("0.050000"));
    }

    @Test
    void defaultTargetsForOneAndTwoHoldingsAndForNone() {
        assertThat(risk.defaultTargets(snapshotOf(Pos.worth("A", "100"))))
                .containsExactly(tw("A", "0.950000"), tw("CASH", "0.050000"));
        assertThat(risk.defaultTargets(snapshotOf(Pos.worth("A", "100"), Pos.worth("B", "100"))))
                .containsExactly(tw("A", "0.475000"), tw("B", "0.475000"), tw("CASH", "0.050000"));
        assertThat(risk.defaultTargets(snapshotOf())).isEmpty();
    }

    @Test
    void storedTargetsAreOrderedByKeyWithCashLast() {
        TargetWeightsResult result = risk.targetWeights(five(),
                List.of(tw("CASH", "0.1"), tw("MSFT", "0.5"), tw("AAPL", "0.4")), NOW);

        assertThat(result.isDefault()).isFalse();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.targets()).extracting(TargetWeight::key).containsExactly("AAPL", "MSFT", "CASH");
        assertThat(result.notes()).isEmpty();
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(NOW);
    }

    @Test
    void withoutStoredTargetsTheDefaultPolicyApplies() {
        TargetWeightsResult withHoldings = risk.targetWeights(snapshotOf(Pos.worth("A", "100"), Pos.worth("B", "100")),
                List.of(), NOW);
        TargetWeightsResult nothingHeld = risk.targetWeights(snapshotOf(), List.of(), NOW);

        assertThat(withHoldings.isDefault()).isTrue();
        assertThat(withHoldings.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(withHoldings.targets()).extracting(TargetWeight::key).containsExactly("A", "B", "CASH");
        assertThat(withHoldings.notes()).containsExactly("default policy: equal weight with a 5% cash target");
        assertThat(withHoldings.asOf()).isEqualTo(NOW);
        assertThat(nothingHeld.isDefault()).isTrue();
        assertThat(nothingHeld.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(nothingHeld.targets()).isEmpty();
    }

    // ------------------------------------------------------ target validation

    private void assertViolation(List<TargetWeight> targets, String message) {
        assertThatThrownBy(() -> risk.validateTargets(targets))
                .isInstanceOf(PortfolioRuleViolationException.class)
                .hasMessage(message);
    }

    @Test
    void emptyTargetsAreRejected() {
        assertViolation(List.of(), "targets must not be empty");
        assertViolation(null, "targets must not be empty");
    }

    @Test
    void blankOrTooLongKeysAreRejected() {
        assertViolation(List.of(tw(" ", "1")), "invalid key");
        assertViolation(List.of(tw(null, "1")), "invalid key");
        assertViolation(List.of(tw("A".repeat(33), "1")), "invalid key");
        assertThatCode(() -> risk.validateTargets(List.of(tw("A".repeat(32), "1")))).doesNotThrowAnyException();
    }

    @Test
    void duplicateKeysAfterNormalizationAreRejected() {
        assertViolation(List.of(tw("aapl", "0.5"), tw(" AAPL ", "0.5")), "duplicate key AAPL");
    }

    @Test
    void weightsOutsideZeroToOneAreRejected() {
        assertViolation(List.of(tw("AAPL", "-0.01"), tw("MSFT", "1")), "weight out of range for AAPL");
        assertViolation(List.of(tw("AAPL", "0"), tw("msft", "1.01")), "weight out of range for MSFT");
        assertViolation(List.of(tw("AAPL", null)), "weight out of range for AAPL");
        assertThatCode(() -> risk.validateTargets(List.of(tw("AAPL", "0"), tw("MSFT", "1")))).doesNotThrowAnyException();
    }

    @Test
    void weightsMustSumToOneWithinOneTenThousandth() {
        assertViolation(List.of(tw("A", "0.5"), tw("B", "0.4")), "weights must sum to 1");
        assertViolation(List.of(tw("A", "0.5"), tw("B", "0.50011")), "weights must sum to 1");
        assertViolation(List.of(tw("A", "0.49989"), tw("B", "0.5")), "weights must sum to 1");
        assertThatCode(() -> risk.validateTargets(List.of(tw("A", "0.5"), tw("B", "0.5001")))).doesNotThrowAnyException();
        assertThatCode(() -> risk.validateTargets(List.of(tw("A", "0.4999"), tw("B", "0.5")))).doesNotThrowAnyException();
    }

    @Test
    void checksRunInTheDocumentedOrder() {
        assertViolation(List.of(tw(" ", "5"), tw("A", "0.5")), "invalid key");
        assertViolation(List.of(tw("A", "2"), tw("a", "0.5")), "duplicate key A");
        assertViolation(List.of(tw("A", "2")), "weight out of range for A");
    }

    @Test
    void validTargetsAreNormalizedAndOrderedWithCashLast() {
        List<TargetWeight> normalized = risk.validateTargets(
                List.of(tw("cash", "0.1"), tw(" msft ", "0.5"), tw("aapl", "0.4")));

        assertThat(normalized).containsExactly(tw("AAPL", "0.400000"), tw("MSFT", "0.500000"), tw("CASH", "0.100000"));
        assertThat(normalized).extracting(t -> t.weight().scale()).containsOnly(6);
    }

    // --------------------------------------------------------------- rebalance

    /** A worth 600, B worth 400: weights 0.6 and 0.4 of a 1000 portfolio. */
    private PortfolioSnapshot ab() {
        return snapshotOf(Pos.worth("A", "600"), Pos.worth("B", "400"));
    }

    private static RebalanceItem item(RebalanceResult result, String key) {
        return result.items().stream().filter(i -> i.key().equals(key)).findFirst().orElseThrow();
    }

    @Test
    void rebalanceRenormalizesTargetsOverTheInvestedPartAndSignsTheNotional() {
        PortfolioSnapshot snapshot = ab();

        RebalanceResult result = risk.rebalance(snapshot,
                List.of(tw("A", "0.4"), tw("B", "0.4"), tw("CASH", "0.2")), bd("5"));

        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(snapshot.asOf());
        assertNum(result.thresholdPp(), "5");
        assertThat(result.notes()).containsExactly(REBALANCE_CASH_NOTE);
        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("A", "B", "CASH");
        RebalanceItem a = item(result, "A");
        assertNum(a.target(), "0.5");
        assertNum(a.current(), "0.6");
        assertNum(a.gapPp(), "-10");
        assertThat(a.direction()).isEqualTo(RebalanceDirection.REDUCE);
        assertNum(a.notionalToClose(), "-100");
        RebalanceItem b = item(result, "B");
        assertNum(b.target(), "0.5");
        assertNum(b.current(), "0.4");
        assertNum(b.gapPp(), "10");
        assertThat(b.direction()).isEqualTo(RebalanceDirection.INCREASE);
        assertNum(b.notionalToClose(), "100");
        assertThat(a.gapPp().scale()).isEqualTo(4);
        assertThat(a.notionalToClose().scale()).isEqualTo(4);
    }

    @Test
    void cashRowCarriesOnlyItsTargetAndIsAlwaysLast() {
        RebalanceResult result = risk.rebalance(ab(), List.of(tw("A", "0.3"), tw("B", "0.3"), tw("CASH", "0.4")), bd("5"));

        RebalanceItem cash = result.items().get(result.items().size() - 1);
        assertThat(cash.key()).isEqualTo("CASH");
        assertNum(cash.target(), "0.4");
        assertThat(cash.current()).isNull();
        assertThat(cash.gapPp()).isNull();
        assertThat(cash.direction()).isNull();
        assertThat(cash.notionalToClose()).isNull();
    }

    @Test
    void directionStartsStrictlyAboveTheThreshold() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.worth("A", "550"), Pos.worth("B", "450"));
        List<TargetWeight> targets = List.of(tw("A", "0.5"), tw("B", "0.5"));

        RebalanceResult atThreshold = risk.rebalance(snapshot, targets, bd("5"));
        RebalanceResult justBelow = risk.rebalance(snapshot, targets, bd("4.9999"));

        assertThat(atThreshold.items()).extracting(RebalanceItem::direction)
                .containsExactly(RebalanceDirection.NONE, RebalanceDirection.NONE);
        assertThat(atThreshold.items()).extracting(RebalanceItem::notionalToClose).containsOnlyNulls();
        assertNum(item(atThreshold, "A").gapPp(), "-5");
        assertNum(item(atThreshold, "B").gapPp(), "5");
        assertThat(justBelow.items()).extracting(RebalanceItem::key).containsExactly("A", "B");
        assertThat(item(justBelow, "A").direction()).isEqualTo(RebalanceDirection.REDUCE);
        assertNum(item(justBelow, "A").notionalToClose(), "-50");
        assertThat(item(justBelow, "B").direction()).isEqualTo(RebalanceDirection.INCREASE);
        assertNum(item(justBelow, "B").notionalToClose(), "50");
    }

    @Test
    void targetKeyThatIsNotHeldAndHoldingWithoutATargetAreBothReported() {
        RebalanceResult result = risk.rebalance(ab(), List.of(tw("A", "0.5"), tw("C", "0.5")), bd("5"));

        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("C", "B", "A");
        RebalanceItem c = item(result, "C");
        assertNum(c.target(), "0.5");
        assertNum(c.current(), "0");
        assertNum(c.gapPp(), "50");
        assertThat(c.direction()).isEqualTo(RebalanceDirection.INCREASE);
        assertNum(c.notionalToClose(), "500");
        RebalanceItem b = item(result, "B");
        assertNum(b.target(), "0");
        assertNum(b.current(), "0.4");
        assertNum(b.gapPp(), "-40");
        assertThat(b.direction()).isEqualTo(RebalanceDirection.REDUCE);
        assertNum(b.notionalToClose(), "-400");
        assertNum(item(result, "A").gapPp(), "-10");
    }

    @Test
    void onlyACashTargetMakesEveryHoldingTargetZero() {
        RebalanceResult result = risk.rebalance(ab(), List.of(tw("CASH", "1")), bd("5"));

        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("A", "B", "CASH");
        assertNum(item(result, "A").target(), "0");
        assertNum(item(result, "A").gapPp(), "-60");
        assertNum(item(result, "A").notionalToClose(), "-600");
        assertNum(item(result, "B").gapPp(), "-40");
        assertNum(item(result, "CASH").target(), "1");
    }

    @Test
    void incompletePricingNullsEveryGapFieldButKeepsTheTarget() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.worth("A", "600"), Pos.unpriced("B"));

        RebalanceResult result = risk.rebalance(snapshot, List.of(tw("A", "0.4"), tw("B", "0.4"), tw("CASH", "0.2")),
                bd("5"));

        assertThat(snapshot.value()).isNull();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("A", "B", "CASH");
        for (String key : List.of("A", "B")) {
            RebalanceItem it = item(result, key);
            assertNum(it.target(), "0.5");
            assertThat(it.current()).isNull();
            assertThat(it.gapPp()).isNull();
            assertThat(it.direction()).isNull();
            assertThat(it.notionalToClose()).isNull();
        }
        assertThat(result.notes()).containsExactly("B: no price history", REBALANCE_CASH_NOTE);
    }

    @Test
    void storedTargetsWithNothingHeldMeasureFromZeroAndHaveNoNotional() {
        RebalanceResult result = risk.rebalance(snapshotOf(), List.of(tw("A", "0.7"), tw("CASH", "0.3")), bd("5"));

        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("A", "CASH");
        RebalanceItem a = item(result, "A");
        assertNum(a.target(), "1");
        assertNum(a.current(), "0");
        assertNum(a.gapPp(), "100");
        assertThat(a.direction()).isEqualTo(RebalanceDirection.INCREASE);
        assertThat(a.notionalToClose()).isNull();
        assertNum(item(result, "CASH").target(), "0.3");
        assertThat(result.notes()).containsExactly(REBALANCE_CASH_NOTE, "nothing is held");
        assertThat(risk.rebalance(snapshotOf(), List.of(tw("A", "0.7"), tw("CASH", "0.3")), bd("100")).items().get(0)
                .direction()).isEqualTo(RebalanceDirection.NONE);
    }

    @Test
    void noHoldingsAndNoStoredTargetsIsEmpty() {
        for (List<TargetWeight> stored : java.util.Arrays.<List<TargetWeight>>asList(null, List.of())) {
            RebalanceResult result = risk.rebalance(snapshotOf(), stored, bd("5"));

            assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
            assertThat(result.items()).isEmpty();
            assertThat(result.currency()).isEqualTo("TRY");
            assertNum(result.thresholdPp(), "5");
        }
    }

    @Test
    void withoutStoredTargetsTheDefaultPolicyDrivesTheSuggestions() {
        RebalanceResult result = risk.rebalance(ab(), null, bd("5"));

        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("A", "B", "CASH");
        assertNum(item(result, "A").target(), "0.5");
        assertNum(item(result, "A").gapPp(), "-10");
        assertThat(item(result, "A").direction()).isEqualTo(RebalanceDirection.REDUCE);
        assertNum(item(result, "B").gapPp(), "10");
        assertNum(item(result, "CASH").target(), "0.05");
    }

    @Test
    void itemsAreOrderedByAbsoluteGapDescendingThenKey() {
        PortfolioSnapshot snapshot = snapshotOf(Pos.worth("A", "100"), Pos.worth("B", "200"), Pos.worth("C", "300"),
                Pos.worth("D", "400"));

        RebalanceResult result = risk.rebalance(snapshot,
                List.of(tw("A", "0.25"), tw("B", "0.25"), tw("C", "0.25"), tw("D", "0.25")), bd("1"));

        // current 0.1 / 0.2 / 0.3 / 0.4 against 0.25: gaps +15, +5, -5, -15
        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("A", "D", "B", "C");
        assertNum(item(result, "A").gapPp(), "15");
        assertNum(item(result, "D").gapPp(), "-15");
    }

    @Test
    void thresholdMustBeAboveZeroAndAtMostOneHundred() {
        for (String bad : List.of("0", "-1", "100.0001", "101")) {
            assertThatThrownBy(() -> risk.rebalance(ab(), null, bd(bad))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> risk.validateThresholdPp(bd(bad))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> risk.rebalance(ab(), null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> risk.rebalance(ab(), null, bd("100"))).doesNotThrowAnyException();
        assertThatCode(() -> risk.rebalance(ab(), null, bd("0.0001"))).doesNotThrowAnyException();
    }

    // ------------------------------------------------------------------ misc

    @Test
    void normalizeKeyTrimsAndUpperCasesIndependentlyOfTheLocale() {
        assertThat(PortfolioRiskCalculator.normalizeKey(" thyao ")).isEqualTo("THYAO");
        assertThat(PortfolioRiskCalculator.normalizeKey("istanbul")).isEqualTo("ISTANBUL");
    }
}

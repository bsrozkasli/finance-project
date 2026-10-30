package com.ozkaslibasar.financeproject.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import com.ozkaslibasar.financeproject.domain.model.PortfolioHolding;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionSource;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationBy;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationSlice;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.AssetInfo;
import com.ozkaslibasar.financeproject.domain.model.analytics.GainsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingAnalysis;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsAnalysisResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsSort;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.ValuedHolding;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioLedgerLockPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class PortfolioAnalyticsCalculatorSnapshotTest {

    private static final Instant NOW = Instant.parse("2026-10-30T12:00:00Z");
    private static final Instant OBSERVED = Instant.parse("2026-10-29T21:00:00Z");
    private static final LocalDate D0929 = LocalDate.of(2026, 9, 29);
    private static final LocalDate D1022 = LocalDate.of(2026, 10, 22);
    private static final LocalDate D1028 = LocalDate.of(2026, 10, 28);
    private static final LocalDate D1029 = LocalDate.of(2026, 10, 29);

    private final PortfolioLedgerService ledger =
            new PortfolioLedgerService(mock(PortfolioTransactionPort.class), mock(PortfolioLedgerLockPort.class));
    private final PortfolioAnalyticsCalculator calculator = new PortfolioAnalyticsCalculator(ledger);

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static PortfolioHolding holding(String symbol, String qty, String cost, String ccy) {
        BigDecimal avg = bd(qty).signum() > 0
                ? bd(cost).divide(bd(qty), 4, java.math.RoundingMode.HALF_UP) : BigDecimal.ZERO;
        return new PortfolioHolding(1L, symbol, PortfolioAssetType.US_STOCK, bd(qty), avg, bd(cost),
                BigDecimal.ZERO, ccy);
    }

    private static PriceSeries series(String symbol, Instant observed, Object... dateClosePairs) {
        TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
        for (int i = 0; i < dateClosePairs.length; i += 2) {
            closes.put((LocalDate) dateClosePairs[i], bd((String) dateClosePairs[i + 1]));
        }
        return new PriceSeries(symbol, "USD", closes, observed);
    }

    private static PriceSeries aapl() {
        return series("AAPL", OBSERVED, D0929, "100", LocalDate.of(2026, 9, 30), "110", D1022, "120", D1028, "130",
                D1029, "132");
    }

    private static PriceSeries msft() {
        return series("MSFT", OBSERVED, D0929, "200", D1022, "210", D1028, "220", D1029, "200");
    }

    private PortfolioSnapshot twoHoldingSnapshot() {
        return calculator.snapshot("USD",
                List.of(holding("AAPL", "10", "1000", "USD"), holding("MSFT", "5", "1250", "USD")),
                Map.of("AAPL", aapl(), "MSFT", msft()), NOW);
    }

    /** X, Y, Z: values 50 / 200 / 60, 1D returns 0.25 / 0 / -0.25, pnl 40 / 100 / -10. */
    private PortfolioSnapshot xyzSnapshot() {
        return calculator.snapshot("USD",
                List.of(holding("X", "1", "10", "USD"), holding("Y", "10", "100", "USD"),
                        holding("Z", "2", "70", "USD")),
                Map.of("X", series("X", OBSERVED, D1028, "40", D1029, "50"),
                        "Y", series("Y", OBSERVED, D1028, "20", D1029, "20"),
                        "Z", series("Z", OBSERVED, D1028, "40", D1029, "30")), NOW);
    }

    private static void assertNum(BigDecimal actual, String expected) {
        assertThat(actual).isNotNull();
        assertThat(actual).isEqualByComparingTo(expected);
    }

    @Test
    void allPricedSnapshotHasExactTotals() {
        PortfolioSnapshot s = twoHoldingSnapshot();

        assertThat(s.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(s.currency()).isEqualTo("USD");
        assertThat(s.asOf()).isEqualTo(OBSERVED);
        assertNum(s.value(), "2320");
        assertNum(s.dayChange(), "-80");
        assertNum(s.dayChangePct(), "-0.033333");
        assertNum(s.unrealizedPnl(), "70");
        assertNum(s.unrealizedPnlPct(), "0.031111");
        ValuedHolding a = s.holdings().get(0);
        assertNum(a.price(), "132");
        assertNum(a.previousClose(), "130");
        assertThat(a.priceDate()).isEqualTo(D1029);
        assertNum(a.value(), "1320");
        assertNum(a.pnl(), "320");
        assertNum(a.pnlPct(), "0.32");
        ValuedHolding m = s.holdings().get(1);
        assertNum(m.value(), "1000");
        assertNum(m.pnl(), "-250");
        assertNum(m.pnlPct(), "-0.2");
        assertThat(s.notes()).containsExactly("cash is not modelled by the ledger");
    }

    @Test
    void symbolWithoutSeriesMakesSnapshotPartialAndTotalsNull() {
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("AAPL", "10", "1000", "USD"), holding("MSFT", "5", "1250", "USD")),
                Map.of("AAPL", aapl()), NOW);

        assertThat(s.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(s.value()).isNull();
        assertThat(s.dayChange()).isNull();
        assertThat(s.dayChangePct()).isNull();
        assertThat(s.unrealizedPnl()).isNull();
        assertThat(s.unrealizedPnlPct()).isNull();
        assertNum(s.holdings().get(0).value(), "1320");
        assertThat(s.holdings().get(1).value()).isNull();
        assertThat(s.notes()).containsExactly("MSFT: no price history", "cash is not modelled by the ledger");
        AllocationResult allocation = calculator.allocation(s, AllocationBy.HOLDING, Map.of());
        assertThat(allocation.slices()).allSatisfy(slice -> assertThat(slice.weight()).isNull());
        assertNum(allocation.slices().get(0).value(), "1320");
    }

    @Test
    void holdingInAnotherCurrencyIsUnpricedWithCurrencyNote() {
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("AAPL", "10", "1000", "USD"), holding("TOYO", "3", "300", "EUR")),
                Map.of("AAPL", aapl(), "TOYO", series("TOYO", OBSERVED, D1028, "90", D1029, "100")), NOW);

        assertThat(s.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(s.value()).isNull();
        assertThat(s.holdings().get(1).value()).isNull();
        assertThat(s.notes()).contains("TOYO: currency EUR differs from base USD; no FX conversion");
    }

    @Test
    void currencyComparisonIgnoresCase() {
        PortfolioSnapshot s = calculator.snapshot("usd", List.of(holding("AAPL", "10", "1000", "USD")),
                Map.of("AAPL", aapl()), NOW);

        assertThat(s.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void nothingPricedIsUnavailableAndAsOfFallsBackToNow() {
        PortfolioSnapshot s = calculator.snapshot("USD", List.of(holding("AAPL", "10", "1000", "USD")), Map.of(), NOW);

        assertThat(s.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(s.asOf()).isEqualTo(NOW);
        assertThat(s.value()).isNull();
    }

    @Test
    void noHoldingsIsEmpty() {
        PortfolioSnapshot s = calculator.snapshot("USD", List.of(), Map.of(), NOW);

        assertThat(s.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(s.holdings()).isEmpty();
        assertThat(s.value()).isNull();
        assertThat(s.asOf()).isEqualTo(NOW);
    }

    @Test
    void asOfIsNewestObservationAmongPricedHoldings() {
        Instant older = Instant.parse("2026-10-28T21:00:00Z");
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("AAPL", "10", "1000", "USD"), holding("MSFT", "5", "1250", "USD")),
                Map.of("AAPL", series("AAPL", older, D1028, "130", D1029, "132"), "MSFT", msft()), NOW);

        assertThat(s.asOf()).isEqualTo(OBSERVED);
    }

    @Test
    void dayChangeIsNullWhenASeriesHasOneClose() {
        PortfolioSnapshot s = calculator.snapshot("USD", List.of(holding("AAPL", "10", "1000", "USD")),
                Map.of("AAPL", series("AAPL", OBSERVED, D1029, "132")), NOW);

        assertThat(s.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertNum(s.value(), "1320");
        assertThat(s.dayChange()).isNull();
        assertThat(s.dayChangePct()).isNull();
        assertThat(s.holdings().get(0).previousClose()).isNull();
    }

    @Test
    void pnlPctIsNullAtZeroCostBasis() {
        PortfolioSnapshot s = calculator.snapshot("USD", List.of(holding("AAPL", "10", "0", "USD")),
                Map.of("AAPL", aapl()), NOW);

        assertNum(s.holdings().get(0).pnl(), "1320");
        assertThat(s.holdings().get(0).pnlPct()).isNull();
        assertThat(s.unrealizedPnlPct()).isNull();
    }

    @Test
    void sectorAllocationGroupsAndUsesUnclassifiedBucket() {
        Map<String, AssetInfo> info = Map.of(
                "X", new AssetInfo("X Corp", "Tech"), "Y", new AssetInfo("Y Corp", "Tech"),
                "Z", new AssetInfo("Z Corp", null));

        AllocationResult r = calculator.allocation(xyzSnapshot(), AllocationBy.SECTOR, info);

        assertThat(r.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertNum(r.limitWeight(), "0.45");
        assertThat(r.slices()).extracting(AllocationSlice::key).containsExactly("Tech", "UNCLASSIFIED");
        assertThat(r.slices()).extracting(AllocationSlice::label).containsExactly("Tech", "Sınıflandırılmamış");
        assertNum(r.slices().get(0).value(), "250");
        assertNum(r.slices().get(0).weight(), "0.806452");
        assertNum(r.slices().get(1).value(), "60");
        assertNum(r.slices().get(1).weight(), "0.193548");
        assertThat(r.notes()).contains("cash is not modelled by the ledger");
    }

    @Test
    void holdingAllocationUsesSymbolKeysSortedByValueWithoutCashSlice() {
        AllocationResult r = calculator.allocation(xyzSnapshot(), AllocationBy.HOLDING, Map.of());

        assertNum(r.limitWeight(), "0.25");
        assertThat(r.slices()).extracting(AllocationSlice::key).containsExactly("Y", "Z", "X");
        assertThat(r.slices()).extracting(AllocationSlice::label).containsExactly("Y", "Z", "X");
        assertNum(r.slices().get(0).weight(), "0.645161");
        assertNum(r.slices().get(1).weight(), "0.193548");
        assertNum(r.slices().get(2).weight(), "0.16129");
        assertThat(r.notes()).containsExactly("cash is not modelled by the ledger");
    }

    @Test
    void sectorAllocationPutsUnpricedGroupLastWithNullValue() {
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("AAPL", "10", "1000", "USD"), holding("MSFT", "5", "1250", "USD")),
                Map.of("AAPL", aapl()), NOW);

        AllocationResult r = calculator.allocation(s, AllocationBy.SECTOR,
                Map.of("AAPL", new AssetInfo("Apple", "Tech"), "MSFT", new AssetInfo("Microsoft", "Software")));

        assertThat(r.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(r.slices()).extracting(AllocationSlice::key).containsExactly("Tech", "Software");
        assertThat(r.slices().get(1).value()).isNull();
        assertThat(r.slices().get(0).weight()).isNull();
    }

    @Test
    void gainsCountWinnersAndLosersWithNet() {
        GainsResult g = calculator.gains(twoHoldingSnapshot());

        assertThat(g.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(g.winners()).isEqualTo(1);
        assertThat(g.losers()).isEqualTo(1);
        assertNum(g.net(), "70");
        assertThat(g.notes()).doesNotContain("cash is not modelled by the ledger");
    }

    @Test
    void gainsCountPricedItemsOnlyAndNetIsNullWhenIncomplete() {
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("AAPL", "10", "1000", "USD"), holding("MSFT", "5", "1250", "USD")),
                Map.of("AAPL", aapl()), NOW);

        GainsResult g = calculator.gains(s);

        assertThat(g.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(g.winners()).isEqualTo(1);
        assertThat(g.losers()).isZero();
        assertThat(g.net()).isNull();
        assertThat(g.notes()).containsExactly("MSFT: no price history");
    }

    @Test
    void holdingsAnalysisComputesWindowReturnsAndWeightDelta() {
        PortfolioSnapshot s = twoHoldingSnapshot();
        List<PortfolioHolding> monthAgo = List.of(holding("AAPL", "10", "1000", "USD"),
                holding("MSFT", "10", "2000", "USD"));

        HoldingsAnalysisResult r = calculator.holdingsAnalysis(s, monthAgo, Map.of(),
                Map.of("AAPL", new AssetInfo("Apple", "Tech")), HoldingsSort.WEIGHT);

        assertThat(r.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        HoldingAnalysis a = r.items().get(0);
        assertThat(a.symbol()).isEqualTo("AAPL");
        assertThat(a.name()).isEqualTo("Apple");
        assertThat(a.sector()).isEqualTo("Tech");
        assertNum(a.weight(), "0.568966");
        assertNum(a.dayChange(), "20");
        assertNum(a.return1D(), "0.015385");
        assertNum(a.return1W(), "0.1");
        assertNum(a.return1M(), "0.32");
        assertNum(a.pnl(), "320");
        assertNum(a.weightDelta1M(), "23.5632");
        HoldingAnalysis m = r.items().get(1);
        assertThat(m.name()).isNull();
        assertNum(m.weight(), "0.431034");
        assertNum(m.return1D(), "-0.090909");
        assertNum(m.return1W(), "-0.047619");
        assertNum(m.return1M(), "0");
        assertNum(m.weightDelta1M(), "-23.5632");
    }

    @Test
    void weightDeltaTreatsNewlyHeldSymbolAsZeroWeightThen() {
        PortfolioSnapshot s = twoHoldingSnapshot();
        List<PortfolioHolding> monthAgo = List.of(holding("MSFT", "5", "1000", "USD"));

        HoldingsAnalysisResult r = calculator.holdingsAnalysis(s, monthAgo, Map.of(), Map.of(), HoldingsSort.WEIGHT);

        // then: MSFT is 100 %; now: AAPL 0.568966, MSFT 0.431034
        assertNum(r.items().get(0).weightDelta1M(), "56.8966");
        assertNum(r.items().get(1).weightDelta1M(), "-56.8966");
    }

    @Test
    void weightDeltaUsesSuppliedSeriesForSymbolSoldSince() {
        PortfolioSnapshot s = twoHoldingSnapshot();
        List<PortfolioHolding> monthAgo = List.of(holding("AAPL", "10", "1000", "USD"),
                holding("GONE", "10", "900", "USD"));
        Map<String, PriceSeries> gone = Map.of("GONE", series("GONE", OBSERVED, D0929, "100"));

        HoldingsAnalysisResult r = calculator.holdingsAnalysis(s, monthAgo, gone, Map.of(), HoldingsSort.WEIGHT);

        // then: AAPL 10*100=1000, GONE 10*100=1000 -> 0.5 each; now AAPL 1320/2320, MSFT 1000/2320
        assertNum(r.items().get(0).weightDelta1M(), "6.8966");
        assertNum(r.items().get(1).weightDelta1M(), "43.1034");
        assertThat(r.notes()).containsExactly("cash is not modelled by the ledger");
    }

    @Test
    void weightDeltaIsNullWithNoteWhenASoldSinceSymbolHasNoSeries() {
        PortfolioSnapshot s = twoHoldingSnapshot();
        List<PortfolioHolding> monthAgo = List.of(holding("ZED", "1", "10", "USD"), holding("GONE", "1", "10", "USD"));

        HoldingsAnalysisResult r = calculator.holdingsAnalysis(s, monthAgo, Map.of(), Map.of(), HoldingsSort.WEIGHT);

        assertThat(r.items()).allSatisfy(i -> assertThat(i.weightDelta1M()).isNull());
        assertThat(r.notes()).containsExactly("cash is not modelled by the ledger",
                "weightDelta1M unavailable: GONE not priced one month ago");
    }

    @Test
    void weightDeltaIsNullWithNoteWhenNothingWasHeldThen() {
        HoldingsAnalysisResult r = calculator.holdingsAnalysis(twoHoldingSnapshot(), List.of(), Map.of(), Map.of(),
                HoldingsSort.WEIGHT);

        assertThat(r.items()).allSatisfy(i -> assertThat(i.weightDelta1M()).isNull());
        assertThat(r.notes()).containsExactly("cash is not modelled by the ledger",
                "weightDelta1M unavailable: nothing held on 2026-09-29");
    }

    @Test
    void priceOlderThanFiveDaysGetsALastCloseNote() {
        PortfolioSnapshot s = calculator.snapshot("USD", List.of(holding("OLD", "1", "10", "USD"),
                        holding("EDGE", "1", "10", "USD")),
                Map.of("OLD", series("OLD", OBSERVED, LocalDate.of(2026, 10, 19), "10", LocalDate.of(2026, 10, 20), "11"),
                        "EDGE", series("EDGE", OBSERVED, LocalDate.of(2026, 10, 24), "10",
                                LocalDate.of(2026, 10, 25), "11")), NOW);

        assertThat(s.notes()).contains("OLD: last close 2026-10-20").doesNotContain("EDGE: last close 2026-10-25");
        assertThat(s.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertNum(s.value(), "22");
    }

    @Test
    void staleNoteReachesAllocationGainsAndHoldingsResponses() {
        PortfolioSnapshot s = calculator.snapshot("USD", List.of(holding("OLD", "1", "10", "USD")),
                Map.of("OLD", series("OLD", OBSERVED, LocalDate.of(2026, 10, 19), "10", LocalDate.of(2026, 10, 20), "11")),
                NOW);

        assertThat(calculator.allocation(s, AllocationBy.HOLDING, Map.of()).notes())
                .contains("OLD: last close 2026-10-20");
        assertThat(calculator.gains(s).notes()).contains("OLD: last close 2026-10-20");
        assertThat(calculator.holdingsAnalysis(s, List.of(), Map.of(), Map.of(), HoldingsSort.WEIGHT).notes())
                .contains("OLD: last close 2026-10-20");
    }

    @Test
    void missingPreviousCloseAddsDayChangeNoteNamingTheFirstSymbolAlphabetically() {
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("ZZZ", "1", "10", "USD"), holding("BBB", "1", "10", "USD")),
                Map.of("ZZZ", series("ZZZ", OBSERVED, D1029, "11"), "BBB", series("BBB", OBSERVED, D1029, "11")), NOW);

        assertThat(s.dayChange()).isNull();
        assertThat(s.notes()).contains("dayChange unavailable: BBB has no previous close");
    }

    @Test
    void holdingsAnalysisCarriesAvgCostAndCashNote() {
        HoldingsAnalysisResult r = calculator.holdingsAnalysis(twoHoldingSnapshot(), List.of(), Map.of(), Map.of(),
                HoldingsSort.WEIGHT);

        assertNum(r.items().get(0).avgCost(), "100");
        assertNum(r.items().get(1).avgCost(), "250");
        assertThat(r.notes()).contains("cash is not modelled by the ledger");
        assertNum(twoHoldingSnapshot().holdings().get(0).avgCost(), "100");
    }

    @Test
    void gainsItemsListEveryHoldingSortedByPnlWithUnpricedLast() {
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("W", "1", "10", "USD"), holding("AAPL", "10", "1000", "USD"),
                        holding("MSFT", "5", "1250", "USD")),
                Map.of("AAPL", aapl(), "MSFT", msft()), NOW);

        GainsResult g = calculator.gains(s);

        assertThat(g.items()).extracting(i -> i.symbol()).containsExactly("AAPL", "MSFT", "W");
        assertNum(g.items().get(0).pnl(), "320");
        assertNum(g.items().get(0).pnlPct(), "0.32");
        assertNum(g.items().get(1).pnl(), "-250");
        assertThat(g.items().get(2).pnl()).isNull();
        assertThat(g.items().get(2).pnlPct()).isNull();
    }

    @Test
    void allocationCarriesTotal() {
        assertNum(calculator.allocation(xyzSnapshot(), AllocationBy.HOLDING, Map.of()).total(), "310");
        PortfolioSnapshot partial = calculator.snapshot("USD", List.of(holding("AAPL", "10", "1000", "USD"),
                holding("W", "1", "1", "USD")), Map.of("AAPL", aapl()), NOW);
        assertThat(calculator.allocation(partial, AllocationBy.HOLDING, Map.of()).total()).isNull();
    }

    @Test
    void zeroQuantityHoldingsAreIgnored() {
        PortfolioSnapshot onlyZero = calculator.snapshot("USD", List.of(holding("ZERO", "0", "0", "USD")), Map.of(), NOW);
        PortfolioSnapshot mixed = calculator.snapshot("USD",
                List.of(holding("ZERO", "0", "0", "USD"), holding("AAPL", "10", "1000", "USD")),
                Map.of("AAPL", aapl()), NOW);

        assertThat(onlyZero.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(onlyZero.holdings()).isEmpty();
        assertThat(onlyZero.notes()).doesNotContain("ZERO: no price history");
        assertThat(mixed.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(mixed.holdings()).hasSize(1);
    }

    @Test
    void snapshotExposesPriceDateAndOneMonthAgo() {
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("AAPL", "10", "1000", "USD"), holding("W", "1", "1", "USD"),
                        holding("OLD", "1", "1", "USD")),
                Map.of("AAPL", aapl(), "OLD", series("OLD", OBSERVED, D1022, "5")), NOW);

        assertThat(s.priceDate()).isEqualTo(D1029);
        assertThat(calculator.oneMonthAgo(s)).isEqualTo(D0929);
        PortfolioSnapshot none = calculator.snapshot("USD", List.of(holding("W", "1", "1", "USD")), Map.of(), NOW);
        assertThat(none.priceDate()).isNull();
        assertThat(calculator.oneMonthAgo(none)).isNull();
    }

    @Test
    void holdingsAnalysisReturnsAreNullWithoutReference() {
        PortfolioSnapshot s = calculator.snapshot("USD", List.of(holding("AAPL", "10", "1000", "USD")),
                Map.of("AAPL", series("AAPL", OBSERVED, D1029, "132")), NOW);

        HoldingAnalysis a = calculator.holdingsAnalysis(s, List.of(), Map.of(), Map.of(), HoldingsSort.WEIGHT).items().get(0);

        assertThat(a.return1D()).isNull();
        assertThat(a.return1W()).isNull();
        assertThat(a.return1M()).isNull();
        assertThat(a.dayChange()).isNull();
    }

    @Test
    void holdingsAreSortedByWeightDayChangeAndPnl() {
        PortfolioSnapshot s = xyzSnapshot();

        assertThat(symbols(calculator.holdingsAnalysis(s, List.of(), Map.of(), Map.of(), HoldingsSort.WEIGHT)))
                .containsExactly("Y", "Z", "X");
        assertThat(symbols(calculator.holdingsAnalysis(s, List.of(), Map.of(), Map.of(), HoldingsSort.DAY_CHANGE)))
                .containsExactly("X", "Y", "Z");
        assertThat(symbols(calculator.holdingsAnalysis(s, List.of(), Map.of(), Map.of(), HoldingsSort.PNL)))
                .containsExactly("Y", "X", "Z");
    }

    @Test
    void unpricedHoldingsSortLastAndWeightTiesFallBackToValue() {
        PortfolioSnapshot s = calculator.snapshot("USD",
                List.of(holding("W", "1", "10", "USD"), holding("X", "1", "10", "USD"),
                        holding("Y", "10", "100", "USD")),
                Map.of("X", series("X", OBSERVED, D1028, "40", D1029, "50"),
                        "Y", series("Y", OBSERVED, D1028, "20", D1029, "20")), NOW);

        // totals are null so every weight is null; WEIGHT then orders by value descending, nulls last
        assertThat(symbols(calculator.holdingsAnalysis(s, List.of(), Map.of(), Map.of(), HoldingsSort.WEIGHT)))
                .containsExactly("Y", "X", "W");
        for (HoldingsSort sort : List.of(HoldingsSort.DAY_CHANGE, HoldingsSort.PNL)) {
            List<String> order = symbols(calculator.holdingsAnalysis(s, List.of(), Map.of(), Map.of(), sort));
            assertThat(order.get(2)).isEqualTo("W");
        }
    }

    @Test
    void realizedPnlYtdCountsOnlyTheCurrentYear() {
        List<PortfolioTransaction> txs = List.of(
                tx(1L, PortfolioTransactionAction.BUY, "10", "100", LocalDate.of(2025, 3, 1)),
                tx(2L, PortfolioTransactionAction.SELL, "4", "120", LocalDate.of(2025, 6, 1)),
                tx(3L, PortfolioTransactionAction.SELL, "3", "130", LocalDate.of(2026, 2, 1)),
                tx(4L, PortfolioTransactionAction.DIVIDEND, "0", "5", LocalDate.of(2026, 3, 1)));

        // last year's sell realised 4*(120-100)=80 and is excluded; this year 3*(130-100)=90 plus dividend 5
        assertNum(calculator.realizedPnlYtd(txs, LocalDate.of(2026, 10, 30)), "95");
        assertNum(calculator.realizedPnlYtd(List.of(), LocalDate.of(2026, 10, 30)), "0");
    }

    private static List<String> symbols(HoldingsAnalysisResult r) {
        return r.items().stream().map(HoldingAnalysis::symbol).toList();
    }

    private static PortfolioTransaction tx(Long id, PortfolioTransactionAction action, String qty, String price,
                                           LocalDate date) {
        return new PortfolioTransaction(id, 1L, "default", "AAPL", PortfolioAssetType.US_STOCK, action,
                bd(qty), bd(price), "USD", BigDecimal.ZERO, BigDecimal.ONE, date, PortfolioTransactionSource.MANUAL,
                null, LocalDateTime.of(2026, 1, 1, 0, 0), LocalDateTime.of(2026, 1, 1, 0, 0));
    }
}

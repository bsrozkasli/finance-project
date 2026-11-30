package com.ozkaslibasar.financeproject.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionSource;
import com.ozkaslibasar.financeproject.domain.model.PriceHistory;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationBy;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsSort;
import com.ozkaslibasar.financeproject.domain.model.analytics.MarketScope;
import com.ozkaslibasar.financeproject.domain.model.analytics.OverviewResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PinResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSummaryResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.RiskLevelFilter;
import com.ozkaslibasar.financeproject.domain.model.risk.StoredStopLevel;
import com.ozkaslibasar.financeproject.domain.port.outbound.AssetMetadataPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioLedgerLockPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPinPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.StopLevelPort;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PortfolioAnalyticsServiceTest {

    private static final String USER = "default";
    private static final Instant NOW = Instant.parse("2026-10-30T12:00:00Z");

    private final PortfolioPort portfolioPort = mock(PortfolioPort.class);
    private final PortfolioTransactionPort transactionPort = mock(PortfolioTransactionPort.class);
    private final PortfolioPinPort pinPort = mock(PortfolioPinPort.class);
    private final StopLevelPort stopLevelPort = mock(StopLevelPort.class);
    private final AssetMetadataPort metadataPort = mock(AssetMetadataPort.class);
    private final PriceRefreshService priceRefresh = mock(PriceRefreshService.class);
    private final List<Portfolio> portfolios = new ArrayList<>();
    private PortfolioAnalyticsService service;

    @BeforeEach
    void setUp() {
        PortfolioLedgerService ledger =
                new PortfolioLedgerService(mock(PortfolioTransactionPort.class), mock(PortfolioLedgerLockPort.class));
        PortfolioAnalyticsCalculator calculator = new PortfolioAnalyticsCalculator(ledger);
        PortfolioSnapshotReader reader =
                new PortfolioSnapshotReader(transactionPort, metadataPort, priceRefresh, ledger, calculator);
        service = new PortfolioAnalyticsService(portfolioPort, transactionPort, pinPort, stopLevelPort, reader, ledger,
                calculator, new PortfolioRiskCalculator(calculator), Clock.fixed(NOW, ZoneOffset.UTC));
        when(portfolioPort.findByUserId(USER)).thenReturn(portfolios);
        when(pinPort.findPinnedIds(USER)).thenReturn(Set.of());
        when(metadataPort.fetchMetadata(anyString())).thenReturn(Optional.empty());
        when(transactionPort.findByPortfolioIdAndUserId(org.mockito.ArgumentMatchers.anyLong(), anyString()))
                .thenReturn(List.of());
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private void portfolio(long id, String currency) {
        Portfolio p = new Portfolio(id, USER, "P" + id, currency, null, false, null, null);
        when(portfolioPort.findByIdAndUserId(id, USER)).thenReturn(Optional.of(p));
        portfolios.add(p);
    }

    private final java.util.Map<Long, List<PortfolioTransaction>> txs = new java.util.HashMap<>();

    private void buy(long portfolioId, String symbol, String qty, String price, String currency, String date) {
        PortfolioTransaction t = new PortfolioTransaction(null, portfolioId, USER, symbol, PortfolioAssetType.US_STOCK,
                PortfolioTransactionAction.BUY, bd(qty), bd(price), currency, BigDecimal.ZERO, BigDecimal.ONE,
                LocalDate.parse(date), PortfolioTransactionSource.MANUAL, null, null, null);
        List<PortfolioTransaction> list = txs.computeIfAbsent(portfolioId, k -> new ArrayList<>());
        list.add(t);
        when(transactionPort.findByPortfolioIdAndUserId(portfolioId, USER)).thenReturn(list);
    }

    private final List<StoredStopLevel> stopRows = new ArrayList<>();

    private void stop(long portfolioId, String symbol, String stopLoss, String takeProfit) {
        stopRows.add(new StoredStopLevel(portfolioId, symbol, stopLoss == null ? null : bd(stopLoss),
                takeProfit == null ? null : bd(takeProfit)));
        when(stopLevelPort.findByPortfolioIds(any())).thenReturn(stopRows);
    }

    private void history(String symbol, String range, String... dateClose) {
        List<PriceHistory> rows = new ArrayList<>();
        for (int i = 0; i < dateClose.length; i += 2) {
            BigDecimal c = bd(dateClose[i + 1]);
            rows.add(new PriceHistory(symbol, c, c, c, c, BigDecimal.ONE,
                    LocalDateTime.parse(dateClose[i] + "T21:00:00")));
        }
        when(priceRefresh.getFreshHistory(symbol, "1d", range)).thenReturn(rows);
    }

    // ------------------------------------------------------------ not found
    @Test
    void unknownPortfolioThrowsNoSuchElementForEveryQuery() {
        when(portfolioPort.findByIdAndUserId(99L, USER)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.summary(99L)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.allocation(99L, AllocationBy.HOLDING)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.gains(99L)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.monthlyReturns(99L, 12)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.holdingsAnalysis(99L, HoldingsSort.WEIGHT))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.compositionHistory(99L, 6, 5)).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void setPinnedUnknownThrowsAndKnownReturnsResult() {
        when(pinPort.setPinned(99L, USER, true)).thenReturn(false);
        when(pinPort.setPinned(1L, USER, true)).thenReturn(true);
        assertThatThrownBy(() -> service.setPinned(99L, true)).isInstanceOf(NoSuchElementException.class);
        assertThat(service.setPinned(1L, true)).isEqualTo(new PinResult(1L, true));
    }

    // ------------------------------------------------------------ valuation inputs
    @Test
    void summaryValuesHoldingsAndComputesRealizedYtd() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");

        PortfolioSummaryResult result = service.summary(1L);

        assertThat(result.snapshot().status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.snapshot().value()).isEqualByComparingTo("120");
        assertThat(result.snapshot().asOf()).isEqualTo(Instant.parse("2026-10-29T21:00:00Z"));
        assertThat(result.realizedPnlYtd()).isEqualByComparingTo("0");
    }

    @Test
    void historyFailureLeavesSymbolUnpricedWithoutThrowing() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        when(priceRefresh.getFreshHistory("AAA", "1d", "3mo")).thenThrow(new IllegalStateException("provider down"));

        PortfolioSummaryResult result = service.summary(1L);

        assertThat(result.snapshot().status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.snapshot().value()).isNull();
        assertThat(result.snapshot().asOf()).isEqualTo(NOW);
        assertThat(result.snapshot().notes()).contains("AAA: no price history");
    }

    @Test
    void baseCurrencyMismatchIsUnpriced() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-29", "12");

        assertThat(service.summary(1L).snapshot().notes())
                .contains("AAA: currency USD differs from base TRY; no FX conversion");
    }

    @Test
    void metadataFailureYieldsUnclassifiedSector() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");
        when(metadataPort.fetchMetadata("AAA")).thenThrow(new IllegalStateException("metadata down"));

        AllocationResult result = service.allocation(1L, AllocationBy.SECTOR);

        assertThat(result.slices()).hasSize(1);
        assertThat(result.slices().get(0).key()).isEqualTo("UNCLASSIFIED");
    }

    @Test
    void metadataSectorGroupsSlices() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");
        when(metadataPort.fetchMetadata("AAA")).thenReturn(Optional.of(new AssetMetadataPort.AssetMetadata(
                "AAA", "Alpha", null, null, "USD", "Technology", null, null, "test")));

        assertThat(service.allocation(1L, AllocationBy.SECTOR).slices().get(0).key()).isEqualTo("Technology");
    }

    @Test
    void holdingsAnalysisDoesNotBreakWhenMetadataIsMissing() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-09-29", "9", "2026-10-29", "12");

        var result = service.holdingsAnalysis(1L, HoldingsSort.WEIGHT);

        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).sector()).isNull();
    }

    @Test
    void holdingsAnalysisFetchesMetadataOncePerSymbol() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        buy(1L, "BBB", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-09-29", "9", "2026-10-29", "12");
        history("BBB", "3mo", "2026-09-29", "9", "2026-10-29", "12");

        service.holdingsAnalysis(1L, HoldingsSort.WEIGHT);

        verify(metadataPort, times(1)).fetchMetadata("AAA");
        verify(metadataPort, times(1)).fetchMetadata("BBB");
    }

    @Test
    void overviewAggregateNoteWhenAPortfolioIsNotFullyPriced() {
        portfolio(1L, "USD");
        portfolio(2L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        buy(2L, "BBB", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");
        history("BBB", "3mo");

        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        assertThat(result.aggregate().value()).isNull();
        assertThat(result.aggregate().dayChange()).isNull();
        assertThat(result.notes()).containsExactly("aggregate unavailable: 1 portfolio(s) not fully priced");
    }

    @Test
    void overviewEmptyPortfolioContributesZeroToTheAggregate() {
        portfolio(1L, "USD");
        portfolio(2L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");

        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        assertThat(result.aggregate().value()).isEqualByComparingTo("120");
        assertThat(result.aggregate().dayChange()).isEqualByComparingTo("20");
        assertThat(result.notes()).isEmpty();
    }

    @Test
    void overviewGroupsBaseCurrenciesCaseInsensitively() {
        portfolio(1L, "USD");
        portfolio(2L, "usd");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");

        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        assertThat(result.currency()).isEqualTo("USD");
        assertThat(result.notes()).isEmpty();
        assertThat(result.aggregate().value()).isEqualByComparingTo("120");
    }

    // ------------------------------------------------------------ overview
    @Test
    void overviewFetchesEachSymbolOncePerRequestAcrossPortfolios() {
        portfolio(1L, "USD");
        portfolio(2L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        buy(2L, "AAA", "5", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");

        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        verify(priceRefresh, times(1)).getFreshHistory("AAA", "1d", "3mo");
        assertThat(result.aggregate().value()).isEqualByComparingTo("180");
        assertThat(result.aggregate().portfolioCount()).isEqualTo(2);
        assertThat(result.currency()).isEqualTo("USD");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void overviewOrdersPinnedFirstThenIdAndFiltersAndPages() {
        portfolio(1L, "USD");
        portfolio(2L, "USD");
        portfolio(3L, "USD");
        when(pinPort.findPinnedIds(USER)).thenReturn(Set.of(3L));

        OverviewResult all = service.overview(MarketScope.ALL, null, null, 50, 0);
        assertThat(all.items()).extracting(OverviewResult.Card::portfolioId).containsExactly(3L, 1L, 2L);
        assertThat(all.items().get(0).pinned()).isTrue();
        assertThat(all.total()).isEqualTo(3);

        OverviewResult pinned = service.overview(MarketScope.ALL, true, null, 50, 0);
        assertThat(pinned.items()).extracting(OverviewResult.Card::portfolioId).containsExactly(3L);
        assertThat(pinned.total()).isEqualTo(1);

        OverviewResult page = service.overview(MarketScope.ALL, null, null, 1, 1);
        assertThat(page.items()).extracting(OverviewResult.Card::portfolioId).containsExactly(1L);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.aggregate().portfolioCount()).isEqualTo(3);
    }

    @Test
    void overviewWithoutPortfoliosIsEmpty() {
        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.total()).isZero();
    }

    @Test
    void overviewMarketScopeAndRiskLevelAreUnavailable() {
        portfolio(1L, "USD");
        OverviewResult bist = service.overview(MarketScope.BIST, null, null, 50, 0);
        assertThat(bist.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(bist.items()).isEmpty();
        assertThat(bist.total()).isZero();
        assertThat(bist.notes()).contains("market scope needs instrument identity, which has no source yet (OQ-2)");

        OverviewResult risk = service.overview(MarketScope.ALL, null, RiskLevelFilter.HIGH, 50, 0);
        assertThat(risk.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(risk.items()).isEmpty();
        assertThat(risk.notes()).contains("risk levels await owner confirmation of the risk score (UI2-Q6)");
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    @Test
    void overviewMixedBaseCurrenciesNullsAggregate() {
        portfolio(1L, "USD");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        buy(2L, "BBB", "10", "10", "TRY", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");
        history("BBB", "3mo", "2026-10-28", "10", "2026-10-29", "12");

        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        assertThat(result.currency()).isNull();
        assertThat(result.aggregate().value()).isNull();
        assertThat(result.aggregate().dayChange()).isNull();
        assertThat(result.aggregate().dayChangePct()).isNull();
        assertThat(result.notes()).contains("portfolios use different base currencies; no FX conversion");
    }

    @Test
    void overviewStatusIsWorstCardStatusAndCardCarriesReturnPct() {
        portfolio(1L, "USD");
        portfolio(2L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        buy(2L, "BBB", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");
        when(priceRefresh.getFreshHistory("BBB", "1d", "3mo")).thenThrow(new IllegalStateException("down"));

        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        OverviewResult.Card first = result.items().get(0);
        assertThat(first.positionCount()).isEqualTo(1);
        assertThat(first.returnPct()).isEqualByComparingTo("0.2");
        assertThat(first.riskScore()).isNull();
        assertThat(first.riskLevel()).isNull();
        assertThat(first.pricingComplete()).isTrue();
        assertThat(result.items().get(1).pricingComplete()).isFalse();
        assertThat(result.aggregate().value()).isNull();
    }

    @Test
    void overviewRejectsInvalidPaging() {
        assertThatThrownBy(() -> service.overview(MarketScope.ALL, null, null, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.overview(MarketScope.ALL, null, null, 201, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.overview(MarketScope.ALL, null, null, 50, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------ overview critical risk count
    @Test
    void overviewCountsPortfoliosWithABreachedStopLossOverAllMatchingPortfoliosWithOneQuery() {
        portfolio(1L, "USD");
        portfolio(2L, "USD");
        portfolio(3L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        buy(1L, "BBB", "10", "10", "USD", "2026-01-05");
        buy(2L, "CCC", "10", "10", "USD", "2026-01-05");
        buy(3L, "DDD", "10", "10", "USD", "2026-01-05");
        for (String symbol : List.of("AAA", "BBB", "CCC", "DDD")) {
            history(symbol, "3mo", "2026-10-28", "12", "2026-10-29", "12");
        }
        stop(1L, "AAA", "12", null);   // distance 0: breached
        stop(1L, "BBB", "13", null);   // a second breach in the same portfolio counts once
        stop(2L, "CCC", "6", null);    // room left
        stop(3L, "DDD", null, "11");   // a reached take profit is not a critical risk

        OverviewResult page = service.overview(MarketScope.ALL, null, null, 1, 2);

        assertThat(page.items()).extracting(OverviewResult.Card::portfolioId).containsExactly(3L);
        assertThat(page.aggregate().portfolioCount()).isEqualTo(3);
        assertThat(page.aggregate().criticalRiskCount()).isEqualTo(1);
        assertThat(page.notes()).isEmpty();
        verify(stopLevelPort, times(1)).findByPortfolioIds(List.of(1L, 2L, 3L));
        verify(priceRefresh, times(1)).getFreshHistory("AAA", "1d", "3mo");
    }

    @Test
    void overviewCriticalRiskCountIsZeroWithoutStoredStopLevelsAndAddsNoNote() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "10", "2026-10-29", "12");

        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        assertThat(result.aggregate().criticalRiskCount()).isZero();
        assertThat(result.notes()).isEmpty();
    }

    @Test
    void overviewNotesStopLossesThatCouldNotBeEvaluated() {
        portfolio(1L, "USD");
        portfolio(2L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        buy(2L, "BBB", "10", "10", "USD", "2026-01-05");
        buy(2L, "EEE", "10", "10", "USD", "2026-01-05");
        buy(2L, "FFF", "10", "10", "USD", "2026-01-05");
        history("AAA", "3mo", "2026-10-28", "12", "2026-10-29", "12");
        history("BBB", "3mo");
        history("EEE", "3mo");
        history("FFF", "3mo");
        stop(1L, "AAA", "6", null);
        stop(2L, "BBB", "5", null);    // unpriced stop loss
        stop(2L, "EEE", "5", null);    // unpriced stop loss
        stop(2L, "FFF", null, "20");   // an unpriced take profit is not counted

        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        assertThat(result.aggregate().criticalRiskCount()).isZero();
        assertThat(result.notes()).containsExactly("aggregate unavailable: 1 portfolio(s) not fully priced",
                "criticalRiskCount: 2 stop level(s) could not be evaluated");
    }

    @Test
    void overviewWithoutPortfoliosHasAZeroCriticalRiskCountAndLoadsNoStopLevels() {
        OverviewResult result = service.overview(MarketScope.ALL, null, null, 50, 0);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.aggregate().criticalRiskCount()).isZero();
        verify(stopLevelPort, never()).findByPortfolioIds(any());
    }

    @Test
    void overviewUnavailableFiltersHaveNoCriticalRiskCount() {
        portfolio(1L, "USD");

        assertThat(service.overview(MarketScope.BIST, null, null, 50, 0).aggregate().criticalRiskCount()).isNull();
        assertThat(service.overview(MarketScope.ALL, null, RiskLevelFilter.HIGH, 50, 0).aggregate()
                .criticalRiskCount()).isNull();
        verify(stopLevelPort, never()).findByPortfolioIds(any());
    }

    // ------------------------------------------------------------ series ranges
    @Test
    void monthlyReturnsPicksRangeCoveringWindowPlusOneMonth() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "2y", "2026-10-28", "10", "2026-10-29", "12");

        service.monthlyReturns(1L, 12);

        verify(priceRefresh).getFreshHistory("AAA", "1d", "2y");
    }

    @Test
    void monthlyReturnsCapsAtFiveYearsWithNote() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        history("AAA", "5y", "2026-10-28", "10", "2026-10-29", "12");

        var result = service.monthlyReturns(1L, 60);

        verify(priceRefresh).getFreshHistory("AAA", "1d", "5y");
        assertThat(result.notes()).contains("history range capped at 5y");
    }

    @Test
    void compositionFetchesSeriesForEverySymbolInTransactions() {
        portfolio(1L, "USD");
        buy(1L, "AAA", "10", "10", "USD", "2026-01-05");
        buy(1L, "BBB", "10", "10", "USD", "2026-01-05");
        history("AAA", "1y", "2026-10-29", "12");
        history("BBB", "1y", "2026-10-29", "5");

        var result = service.compositionHistory(1L, 6, 5);

        verify(priceRefresh).getFreshHistory("AAA", "1d", "1y");
        verify(priceRefresh).getFreshHistory("BBB", "1d", "1y");
        assertThat(result.series()).extracting(s -> s.key()).contains("AAA", "BBB");
    }

    @Test
    void rejectsInvalidMonthsAndTop() {
        assertThatThrownBy(() -> service.monthlyReturns(1L, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.monthlyReturns(1L, 61)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.compositionHistory(1L, 37, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.compositionHistory(1L, 6, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.compositionHistory(1L, 6, 11)).isInstanceOf(IllegalArgumentException.class);
    }
}

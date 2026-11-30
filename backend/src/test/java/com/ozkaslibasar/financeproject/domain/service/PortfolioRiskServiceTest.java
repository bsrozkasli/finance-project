package com.ozkaslibasar.financeproject.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ozkaslibasar.financeproject.domain.model.EarningsEvent;
import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionSource;
import com.ozkaslibasar.financeproject.domain.model.PriceHistory;
import com.ozkaslibasar.financeproject.domain.model.ProviderFetch;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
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
import com.ozkaslibasar.financeproject.domain.port.outbound.AssetMetadataPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.MarketCalendarPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioLedgerLockPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPinPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.StopLevelPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.TargetWeightPort;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PortfolioRiskServiceTest {

    private static final String USER = "default";
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final Instant OBSERVED = Instant.parse("2026-11-27T21:00:00Z");
    private static final String UNKNOWN = "Portfolio not found: 99";

    private final PortfolioPort portfolioPort = mock(PortfolioPort.class);
    private final PortfolioTransactionPort transactionPort = mock(PortfolioTransactionPort.class);
    private final PortfolioPinPort pinPort = mock(PortfolioPinPort.class);
    private final StopLevelPort stopLevelPort = mock(StopLevelPort.class);
    private final TargetWeightPort targetWeightPort = mock(TargetWeightPort.class);
    private final MarketCalendarPort marketCalendarPort = mock(MarketCalendarPort.class);
    private final AssetMetadataPort metadataPort = mock(AssetMetadataPort.class);
    private final PriceRefreshService priceRefresh = mock(PriceRefreshService.class);
    private final List<Portfolio> portfolios = new ArrayList<>();
    private final Map<Long, List<PortfolioTransaction>> txs = new HashMap<>();
    private final Map<Long, List<StoredStopLevel>> stops = new HashMap<>();
    private PortfolioRiskService service;

    @BeforeEach
    void setUp() {
        PortfolioLedgerService ledger =
                new PortfolioLedgerService(mock(PortfolioTransactionPort.class), mock(PortfolioLedgerLockPort.class));
        PortfolioAnalyticsCalculator analytics = new PortfolioAnalyticsCalculator(ledger);
        PortfolioSnapshotReader reader =
                new PortfolioSnapshotReader(transactionPort, metadataPort, priceRefresh, ledger, analytics);
        service = new PortfolioRiskService(portfolioPort, pinPort, stopLevelPort, targetWeightPort, marketCalendarPort,
                reader, new PortfolioRiskCalculator(analytics), Clock.fixed(NOW, ZoneOffset.UTC));
        when(portfolioPort.findByUserId(USER)).thenReturn(portfolios);
        when(portfolioPort.findByIdAndUserId(99L, USER)).thenReturn(Optional.empty());
        when(pinPort.findPinnedIds(USER)).thenReturn(Set.of());
        when(metadataPort.fetchMetadata(anyString())).thenReturn(Optional.empty());
        when(transactionPort.findByPortfolioIdAndUserId(anyLong(), anyString())).thenReturn(List.of());
        when(stopLevelPort.findByPortfolioId(anyLong())).thenReturn(List.of());
        when(stopLevelPort.findByPortfolioIds(any())).thenAnswer(invocation -> {
            java.util.Collection<Long> ids = invocation.getArgument(0);
            return stops.entrySet().stream().filter(e -> ids.contains(e.getKey()))
                    .flatMap(e -> e.getValue().stream()).toList();
        });
        when(targetWeightPort.findByPortfolioId(anyLong())).thenReturn(List.of());
        when(marketCalendarPort.fetchEarningsResult(anyList()))
                .thenReturn(ProviderFetch.empty(ProviderFetch.NO_DATA_MESSAGE));
    }

    // ---------------------------------------------------------------- helpers

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private void portfolio(long id, String currency) {
        Portfolio p = new Portfolio(id, USER, "P" + id, currency, null, false, null, null);
        when(portfolioPort.findByIdAndUserId(id, USER)).thenReturn(Optional.of(p));
        portfolios.add(p);
    }

    private void trade(long portfolioId, PortfolioTransactionAction action, String symbol, String qty, String price,
                       String currency, String date) {
        PortfolioTransaction t = new PortfolioTransaction(null, portfolioId, USER, symbol, PortfolioAssetType.US_STOCK,
                action, bd(qty), bd(price), currency, BigDecimal.ZERO, BigDecimal.ONE, LocalDate.parse(date),
                PortfolioTransactionSource.MANUAL, null, null, null);
        List<PortfolioTransaction> list = txs.computeIfAbsent(portfolioId, k -> new ArrayList<>());
        list.add(t);
        when(transactionPort.findByPortfolioIdAndUserId(portfolioId, USER)).thenReturn(list);
    }

    private void buy(long portfolioId, String symbol, String qty, String price, String currency) {
        trade(portfolioId, PortfolioTransactionAction.BUY, symbol, qty, price, currency, "2026-01-05");
    }

    private void sell(long portfolioId, String symbol, String qty, String price, String currency) {
        trade(portfolioId, PortfolioTransactionAction.SELL, symbol, qty, price, currency, "2026-02-05");
    }

    /** Daily closes ({@code date, close} pairs) of one symbol for the 3-month snapshot range. */
    private void history(String symbol, String... dateClose) {
        List<PriceHistory> rows = new ArrayList<>();
        for (int i = 0; i < dateClose.length; i += 2) {
            BigDecimal c = bd(dateClose[i + 1]);
            rows.add(new PriceHistory(symbol, c, c, c, c, BigDecimal.ONE,
                    LocalDateTime.parse(dateClose[i] + "T21:00:00")));
        }
        when(priceRefresh.getFreshHistory(symbol, "1d", "3mo")).thenReturn(rows);
    }

    /** A symbol whose newest two closes are {@code close} (so its day change is zero). */
    private void closeAt(String symbol, String close) {
        history(symbol, "2026-11-26", close, "2026-11-27", close);
    }

    private void stored(long portfolioId, String symbol, String stopLoss, String takeProfit) {
        stops.computeIfAbsent(portfolioId, k -> new ArrayList<>()).add(new StoredStopLevel(portfolioId, symbol,
                stopLoss == null ? null : bd(stopLoss), takeProfit == null ? null : bd(takeProfit)));
        when(stopLevelPort.findByPortfolioId(portfolioId)).thenReturn(stops.get(portfolioId));
    }

    private static List<TargetWeight> targets(String... keyWeight) {
        List<TargetWeight> list = new ArrayList<>();
        for (int i = 0; i < keyWeight.length; i += 2) {
            list.add(new TargetWeight(keyWeight[i], bd(keyWeight[i + 1])));
        }
        return list;
    }

    // -------------------------------------------------------------- not found

    @Test
    void unknownPortfolioThrowsNoSuchElementOnEveryMethodAndWritesNothing() {
        assertThatThrownBy(() -> service.stopLevels(99L)).isInstanceOf(NoSuchElementException.class)
                .hasMessage(UNKNOWN);
        assertThatThrownBy(() -> service.putStopLevel(99L, "AAA", bd("90"), null))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.deleteStopLevel(99L, "AAA")).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.riskAlerts(99L, null)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.targetWeights(99L)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.putTargetWeights(99L, targets("AAA", "1")))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.rebalance(99L, bd("5"))).isInstanceOf(NoSuchElementException.class);

        verify(stopLevelPort, never()).upsert(any());
        verify(stopLevelPort, never()).delete(anyLong(), anyString());
        verify(targetWeightPort, never()).replace(anyLong(), anyList());
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    // -------------------------------------------------------------- stopLevels

    @Test
    void stopLevelsEvaluatesStoredRowsAgainstTheNewestClose() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        closeAt("AAA", "100");
        stored(1L, "AAA", "98", "120");

        StopLevelsResult result = service.stopLevels(1L);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(OBSERVED);
        assertThat(result.atRiskThreshold()).isEqualByComparingTo("0.03");
        assertThat(result.nearThreshold()).isEqualByComparingTo("0.07");
        assertThat(result.items()).extracting(StopLevelItem::type)
                .containsExactly(StopLevelType.STOP_LOSS, StopLevelType.TAKE_PROFIT);
        StopLevelItem stop = result.items().get(0);
        assertThat(stop.portfolioId()).isEqualTo(1L);
        assertThat(stop.portfolioName()).isEqualTo("P1");
        assertThat(stop.price()).isEqualByComparingTo("100");
        assertThat(stop.distance()).isEqualByComparingTo("0.02");
        assertThat(stop.status()).isEqualTo(StopStatus.AT_RISK);
        assertThat(result.items().get(1).distance()).isEqualByComparingTo("0.2");
        assertThat(result.items().get(1).status()).isEqualTo(StopStatus.SAFE);
        verify(stopLevelPort).findByPortfolioId(1L);
    }

    @Test
    void stopLevelsWithoutStoredRowsIsEmpty() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        closeAt("AAA", "100");

        StopLevelsResult result = service.stopLevels(1L);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
        assertThat(result.asOf()).isEqualTo(NOW);
    }

    @Test
    void stopLevelsPriceFailureLeavesTheSymbolUnpriced() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        when(priceRefresh.getFreshHistory("AAA", "1d", "3mo")).thenThrow(new IllegalStateException("provider down"));
        stored(1L, "AAA", "90", null);

        StopLevelsResult result = service.stopLevels(1L);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).price()).isNull();
        assertThat(result.items().get(0).distance()).isNull();
        assertThat(result.items().get(0).status()).isEqualTo(StopStatus.NA);
    }

    @Test
    void stopLevelsIgnoresRowsOfClosedPositionsWithANote() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        sell(1L, "AAA", "10", "90", "TRY");
        closeAt("AAA", "100");
        stored(1L, "AAA", "90", null);

        StopLevelsResult result = service.stopLevels(1L);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.notes()).containsExactly("AAA: position closed; stored levels ignored");
        verify(stopLevelPort, never()).delete(anyLong(), anyString());
    }

    // ----------------------------------------------------------- putStopLevel

    @Test
    void putStopLevelNormalizesTheSymbolStoresTheRowAndAnswersWithTheStopLossItem() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        closeAt("AAA", "100");

        StopLevelItem item = service.putStopLevel(1L, " aaa ", bd("90"), bd("130"));

        ArgumentCaptor<StoredStopLevel> row = ArgumentCaptor.forClass(StoredStopLevel.class);
        verify(stopLevelPort).upsert(row.capture());
        assertThat(row.getValue().portfolioId()).isEqualTo(1L);
        assertThat(row.getValue().symbol()).isEqualTo("AAA");
        assertThat(row.getValue().stopLoss()).isEqualByComparingTo("90");
        assertThat(row.getValue().takeProfit()).isEqualByComparingTo("130");
        assertThat(item.type()).isEqualTo(StopLevelType.STOP_LOSS);
        assertThat(item.symbol()).isEqualTo("AAA");
        assertThat(item.portfolioName()).isEqualTo("P1");
        assertThat(item.price()).isEqualByComparingTo("100");
        assertThat(item.level()).isEqualByComparingTo("90");
        assertThat(item.distance()).isEqualByComparingTo("0.1");
        assertThat(item.status()).isEqualTo(StopStatus.SAFE);
    }

    @Test
    void putStopLevelWithOnlyATakeProfitAnswersWithTheTakeProfitItemAndClearsTheStop() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        closeAt("AAA", "100");

        StopLevelItem item = service.putStopLevel(1L, "AAA", null, bd("120"));

        ArgumentCaptor<StoredStopLevel> row = ArgumentCaptor.forClass(StoredStopLevel.class);
        verify(stopLevelPort).upsert(row.capture());
        assertThat(row.getValue().stopLoss()).isNull();
        assertThat(row.getValue().takeProfit()).isEqualByComparingTo("120");
        assertThat(item.type()).isEqualTo(StopLevelType.TAKE_PROFIT);
        assertThat(item.distance()).isEqualByComparingTo("0.2");
    }

    @Test
    void putStopLevelOnAnUnpricedOpenPositionAnswersWithAnNaItem() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        when(priceRefresh.getFreshHistory("AAA", "1d", "3mo")).thenThrow(new IllegalStateException("provider down"));

        StopLevelItem item = service.putStopLevel(1L, "AAA", bd("90"), null);

        verify(stopLevelPort).upsert(any());
        assertThat(item.price()).isNull();
        assertThat(item.distance()).isNull();
        assertThat(item.status()).isEqualTo(StopStatus.NA);
    }

    @Test
    void putStopLevelRejectsRuleViolationsWithTheExactMessageAndStoresNothing() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        buy(1L, "OLD", "5", "10", "TRY");
        sell(1L, "OLD", "5", "12", "TRY");
        closeAt("AAA", "100");
        closeAt("OLD", "12");

        assertThatThrownBy(() -> service.putStopLevel(1L, "AAA", null, null))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("at least one level is required");
        assertThatThrownBy(() -> service.putStopLevel(1L, "AAA", BigDecimal.ZERO, null))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("levels must be positive");
        assertThatThrownBy(() -> service.putStopLevel(1L, "AAA", null, bd("-1")))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("levels must be positive");
        assertThatThrownBy(() -> service.putStopLevel(1L, " zzz ", bd("90"), null))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("no open position for ZZZ");
        assertThatThrownBy(() -> service.putStopLevel(1L, "old", bd("90"), null))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("no open position for OLD");

        verify(stopLevelPort, never()).upsert(any());
    }

    // -------------------------------------------------------- deleteStopLevel

    @Test
    void deleteStopLevelRemovesTheNormalizedSymbolRowEvenWhenNothingWasStored() {
        portfolio(1L, "TRY");

        service.deleteStopLevel(1L, " aaa ");

        verify(stopLevelPort).delete(1L, "AAA");
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    // ------------------------------------------------------ upcomingStopLevels

    @Test
    void upcomingFetchesEachSymbolOncePerRequestAcrossPortfoliosAndLoadsStopsWithOneCall() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        buy(2L, "AAA", "5", "80", "TRY");
        closeAt("AAA", "100");
        stored(1L, "AAA", "98", null);
        stored(2L, "AAA", "90", null);

        StopLevelsResult result = service.upcomingStopLevels(false, 8);

        verify(priceRefresh, times(1)).getFreshHistory("AAA", "1d", "3mo");
        verify(stopLevelPort, times(1)).findByPortfolioIds(List.of(1L, 2L));
        assertThat(result.items()).extracting(StopLevelItem::portfolioId).containsExactly(1L, 2L);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.asOf()).isEqualTo(OBSERVED);
    }

    @Test
    void upcomingPinnedOnlyKeepsPinnedPortfoliosAndAllOtherwise() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        buy(2L, "BBB", "10", "80", "TRY");
        closeAt("AAA", "100");
        closeAt("BBB", "100");
        stored(1L, "AAA", "90", null);
        stored(2L, "BBB", "90", null);
        when(pinPort.findPinnedIds(USER)).thenReturn(Set.of(2L));

        StopLevelsResult pinned = service.upcomingStopLevels(true, 8);
        assertThat(pinned.items()).extracting(StopLevelItem::portfolioId).containsExactly(2L);
        verify(stopLevelPort).findByPortfolioIds(List.of(2L));
        verify(priceRefresh, never()).getFreshHistory("AAA", "1d", "3mo");

        StopLevelsResult all = service.upcomingStopLevels(false, 8);
        assertThat(all.items()).extracting(StopLevelItem::portfolioId).containsExactlyInAnyOrder(1L, 2L);
    }

    @Test
    void upcomingCutsToTheLimitAfterOrderingAndKeepsStatusOverTheUncutSet() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        portfolio(3L, "TRY");
        buy(1L, "AAA", "10", "80", "TRY");
        buy(2L, "BBB", "10", "80", "TRY");
        buy(3L, "CCC", "10", "80", "TRY");
        closeAt("AAA", "100");
        closeAt("BBB", "100");
        when(priceRefresh.getFreshHistory("CCC", "1d", "3mo")).thenThrow(new IllegalStateException("provider down"));
        stored(1L, "AAA", "98", null);   // distance 0.02
        stored(2L, "BBB", "99", null);   // distance 0.01, the most urgent
        stored(3L, "CCC", "50", null);   // unpriced, ordered last

        StopLevelsResult result = service.upcomingStopLevels(false, 1);

        assertThat(result.items()).extracting(StopLevelItem::symbol).containsExactly("BBB");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        StopLevelsResult uncut = service.upcomingStopLevels(false, 3);
        assertThat(uncut.items()).extracting(StopLevelItem::symbol).containsExactly("BBB", "AAA", "CCC");
        assertThat(uncut.items().get(2).status()).isEqualTo(StopStatus.NA);
    }

    @Test
    void upcomingWithMixedBaseCurrenciesHasNoCurrencyAndANote() {
        portfolio(1L, "TRY");
        portfolio(2L, "USD");
        buy(1L, "AAA", "10", "80", "TRY");
        buy(2L, "BBB", "10", "80", "USD");
        closeAt("AAA", "100");
        closeAt("BBB", "100");
        stored(1L, "AAA", "90", null);
        stored(2L, "BBB", "90", null);

        StopLevelsResult result = service.upcomingStopLevels(false, 8);

        assertThat(result.currency()).isNull();
        assertThat(result.notes()).contains("portfolios use different base currencies");
        assertThat(result.items()).hasSize(2);
    }

    @Test
    void upcomingWithoutMatchingPortfoliosIsEmptyAndLoadsNothing() {
        StopLevelsResult result = service.upcomingStopLevels(true, 8);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
        assertThat(result.asOf()).isEqualTo(NOW);
        verify(stopLevelPort, never()).findByPortfolioIds(any());
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    @Test
    void upcomingRejectsALimitOutsideOneToFiftyBeforeLoadingAnything() {
        assertThatThrownBy(() -> service.upcomingStopLevels(true, 0)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("limit must be between 1 and 50");
        assertThatThrownBy(() -> service.upcomingStopLevels(true, 51)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("limit must be between 1 and 50");
        assertThat(service.upcomingStopLevels(true, 1).status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(service.upcomingStopLevels(true, 50).status()).isEqualTo(AnalyticsStatus.EMPTY);

        verify(portfolioPort, times(2)).findByUserId(USER);
    }

    // -------------------------------------------------------------- riskAlerts

    @Test
    void riskAlertsRaisesStopBreachedAndFiltersItemsButNotCounts() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        buy(1L, "BBB", "10", "100", "TRY");
        closeAt("AAA", "100");
        closeAt("BBB", "100");
        stored(1L, "AAA", "100", null);

        RiskAlertsResult all = service.riskAlerts(1L, null);
        RiskAlertsResult critical = service.riskAlerts(1L, AlertSeverity.CRITICAL);

        assertThat(all.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(all.currency()).isEqualTo("TRY");
        assertThat(all.asOf()).isEqualTo(OBSERVED);
        assertThat(all.items()).extracting(RiskAlert::code).startsWith(RiskAlertCode.STOP_BREACHED);
        assertThat(all.items().get(0).symbol()).isEqualTo("AAA");
        assertThat(all.items().get(0).severity()).isEqualTo(AlertSeverity.CRITICAL);
        assertThat(critical.items()).extracting(RiskAlert::code).containsExactly(RiskAlertCode.STOP_BREACHED);
        assertThat(critical.counts()).isEqualTo(all.counts());
        assertThat(critical.counts().critical()).isEqualTo(1);
        assertThat(all.riskScore()).isNull();
        assertThat(all.riskLevel()).isNull();
        assertThat(all.policyVersion()).isEqualTo("s2-default-2026-11-30");
        assertThat(all.notes()).contains("risk score awaits owner confirmation (UI2-Q6)");
    }

    @Test
    void riskAlertsUsesTheMetadataSectorForSectorConcentration() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        buy(1L, "BBB", "10", "100", "TRY");
        closeAt("AAA", "100");
        closeAt("BBB", "100");
        when(metadataPort.fetchMetadata("AAA")).thenReturn(Optional.of(new AssetMetadataPort.AssetMetadata(
                "AAA", "Alpha", null, null, "TRY", "Technology", null, null, "test")));
        when(metadataPort.fetchMetadata("BBB")).thenReturn(Optional.of(new AssetMetadataPort.AssetMetadata(
                "BBB", "Beta", null, null, "TRY", "Technology", null, null, "test")));

        RiskAlertsResult result = service.riskAlerts(1L, null);

        assertThat(result.items()).filteredOn(a -> a.code() == RiskAlertCode.SECTOR_CONCENTRATION).singleElement()
                .satisfies(alert -> {
                    assertThat(alert.symbol()).isNull();
                    assertThat(alert.observed()).isEqualByComparingTo("1");
                    assertThat(alert.message()).startsWith("Technology sektörü portföyün %100.0");
                });
    }

    @Test
    void riskAlertsRaisesUpcomingEarningsInsideTheSevenDayWindowFromTheClockDate() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        buy(1L, "BBB", "10", "100", "TRY");
        buy(1L, "CCC", "10", "100", "TRY");
        closeAt("AAA", "100");
        closeAt("BBB", "100");
        closeAt("CCC", "100");
        when(marketCalendarPort.fetchEarningsResult(List.of("AAA", "BBB", "CCC"))).thenReturn(ProviderFetch.ok(List.of(
                new EarningsEvent("AAA", "2026-12-07", null, null, null, null, null),
                new EarningsEvent("BBB", "2026-12-08", null, null, null, null, null),
                new EarningsEvent("CCC", "not-a-date", null, null, null, null, null))));

        RiskAlertsResult result = service.riskAlerts(1L, AlertSeverity.INFO);

        assertThat(result.items()).singleElement().satisfies(alert -> {
            assertThat(alert.code()).isEqualTo(RiskAlertCode.UPCOMING_EARNINGS);
            assertThat(alert.symbol()).isEqualTo("AAA");
            assertThat(alert.message()).isEqualTo("AAA 2026-12-07 tarihinde finansal sonuç açıklayacak.");
        });
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        verify(marketCalendarPort, times(1)).fetchEarningsResult(List.of("AAA", "BBB", "CCC"));
    }

    @Test
    void riskAlertsTreatsAnEmptyEarningsOutcomeAsNoEarningsNotAsAFailure() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        closeAt("AAA", "100");
        when(marketCalendarPort.fetchEarningsResult(anyList()))
                .thenReturn(ProviderFetch.empty(ProviderFetch.NO_DATA_MESSAGE));

        RiskAlertsResult result = service.riskAlerts(1L, null);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.skipped()).noneMatch(rule -> rule.rule() == RiskAlertCode.UPCOMING_EARNINGS);
        assertThat(result.items()).noneMatch(a -> a.code() == RiskAlertCode.UPCOMING_EARNINGS);
    }

    @Test
    void riskAlertsTurnsAnEarningsFailureIntoASkippedRuleAndAPartialStatus() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        closeAt("AAA", "100");
        when(marketCalendarPort.fetchEarningsResult(anyList())).thenThrow(new IllegalStateException("calendar down"));

        RiskAlertsResult result = service.riskAlerts(1L, null);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.skipped()).contains(
                new SkippedRule(null, RiskAlertCode.UPCOMING_EARNINGS, "earnings calendar unavailable"));
        assertThat(result.items()).noneMatch(a -> a.code() == RiskAlertCode.UPCOMING_EARNINGS);
    }

    @Test
    void riskAlertsTurnsAFailedEarningsOutcomeIntoASkippedRuleAndAPartialStatus() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        closeAt("AAA", "100");
        when(marketCalendarPort.fetchEarningsResult(anyList()))
                .thenReturn(ProviderFetch.failed("Provider request failed"));

        RiskAlertsResult result = service.riskAlerts(1L, null);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.skipped()).contains(
                new SkippedRule(null, RiskAlertCode.UPCOMING_EARNINGS, "earnings calendar unavailable"));
        assertThat(result.items()).noneMatch(a -> a.code() == RiskAlertCode.UPCOMING_EARNINGS);
    }

    @Test
    void riskAlertsTreatsRateLimitedAndInsufficientEarningsOutcomesAsFailedFetches() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        closeAt("AAA", "100");
        when(marketCalendarPort.fetchEarningsResult(anyList()))
                .thenReturn(ProviderFetch.rateLimited("Provider rate limited"))
                .thenReturn(ProviderFetch.insufficientData("Insufficient history"));

        for (int call = 0; call < 2; call++) {
            RiskAlertsResult result = service.riskAlerts(1L, null);

            assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
            assertThat(result.skipped()).contains(
                    new SkippedRule(null, RiskAlertCode.UPCOMING_EARNINGS, "earnings calendar unavailable"));
        }
    }

    @Test
    void riskAlertsTreatsANullEarningsAnswerAsAFailedFetch() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        closeAt("AAA", "100");
        when(marketCalendarPort.fetchEarningsResult(anyList())).thenReturn(null);

        RiskAlertsResult result = service.riskAlerts(1L, null);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.skipped()).contains(
                new SkippedRule(null, RiskAlertCode.UPCOMING_EARNINGS, "earnings calendar unavailable"));
    }

    @Test
    void riskAlertsPriceFailureMakesTheSymbolUnpricedAndSkipsItsRules() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        when(priceRefresh.getFreshHistory("AAA", "1d", "3mo")).thenThrow(new IllegalStateException("provider down"));
        stored(1L, "AAA", "90", null);

        RiskAlertsResult result = service.riskAlerts(1L, null);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.asOf()).isEqualTo(NOW);
        assertThat(result.items()).isEmpty();
        assertThat(result.skipped()).contains(
                new SkippedRule("AAA", RiskAlertCode.DEEP_LOSS, "no price"),
                new SkippedRule("AAA", RiskAlertCode.STOP_BREACHED, "no price"),
                new SkippedRule(null, RiskAlertCode.HOLDING_CONCENTRATION, "portfolio not fully priced"));
    }

    @Test
    void riskAlertsWithoutOpenHoldingsIsEmptyAndCallsNoProvider() {
        portfolio(1L, "TRY");

        RiskAlertsResult result = service.riskAlerts(1L, null);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
        assertThat(result.skipped()).isEmpty();
        assertThat(result.counts()).isEqualTo(new RiskAlertsResult.Counts(0, 0, 0));
        verify(marketCalendarPort, never()).fetchEarningsResult(anyList());
        verify(metadataPort, never()).fetchMetadata(anyString());
    }

    // ------------------------------------------------------------ targetWeights

    @Test
    void targetWeightsWithStoredRowsAreNotDefaultAndNeedNoPrices() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        when(targetWeightPort.findByPortfolioId(1L)).thenReturn(targets("CASH", "0.1", "BBB", "0.4", "AAA", "0.5"));

        TargetWeightsResult result = service.targetWeights(1L);

        assertThat(result.isDefault()).isFalse();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(NOW);
        assertThat(result.notes()).isEmpty();
        assertThat(result.targets()).extracting(TargetWeight::key).containsExactly("AAA", "BBB", "CASH");
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    @Test
    void targetWeightsFallBackToEqualWeightPlusCashForTheOpenHoldings() {
        portfolio(1L, "TRY");
        buy(1L, "BBB", "10", "100", "TRY");
        buy(1L, "AAA", "10", "100", "TRY");
        closeAt("AAA", "100");
        closeAt("BBB", "100");

        TargetWeightsResult result = service.targetWeights(1L);

        assertThat(result.isDefault()).isTrue();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.notes()).containsExactly("default policy: equal weight with a 5% cash target");
        assertThat(result.targets()).extracting(TargetWeight::key).containsExactly("AAA", "BBB", "CASH");
        assertThat(result.targets().get(0).weight()).isEqualByComparingTo("0.475");
        assertThat(result.targets().get(1).weight()).isEqualByComparingTo("0.475");
        assertThat(result.targets().get(2).weight()).isEqualByComparingTo("0.05");
    }

    @Test
    void targetWeightsWithoutHoldingsOrRowsIsEmpty() {
        portfolio(1L, "TRY");

        TargetWeightsResult result = service.targetWeights(1L);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.isDefault()).isTrue();
        assertThat(result.targets()).isEmpty();
    }

    // --------------------------------------------------------- putTargetWeights

    @Test
    void putTargetWeightsReplacesTheRowsWithNormalizedKeysAndAnswersLikeGet() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "TRY");

        TargetWeightsResult result = service.putTargetWeights(1L, targets(" cash ", "0.4", "aaa", "0.6"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TargetWeight>> rows = ArgumentCaptor.forClass(List.class);
        verify(targetWeightPort).replace(org.mockito.ArgumentMatchers.eq(1L), rows.capture());
        assertThat(rows.getValue()).extracting(TargetWeight::key).containsExactly("AAA", "CASH");
        assertThat(rows.getValue().get(0).weight()).isEqualByComparingTo("0.6");
        assertThat(result.isDefault()).isFalse();
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(NOW);
        assertThat(result.targets()).extracting(TargetWeight::key).containsExactly("AAA", "CASH");
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    @Test
    void putTargetWeightsAcceptsKeysThatAreNotHeld() {
        portfolio(1L, "TRY");

        TargetWeightsResult result = service.putTargetWeights(1L, targets("NEW", "1"));

        verify(targetWeightPort).replace(org.mockito.ArgumentMatchers.eq(1L), anyList());
        assertThat(result.targets()).extracting(TargetWeight::key).containsExactly("NEW");
    }

    @Test
    void putTargetWeightsRejectsRuleViolationsWithTheExactMessageAndStoresNothing() {
        portfolio(1L, "TRY");

        assertThatThrownBy(() -> service.putTargetWeights(1L, List.of()))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("targets must not be empty");
        assertThatThrownBy(() -> service.putTargetWeights(1L, targets("  ", "1")))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("invalid key");
        assertThatThrownBy(() -> service.putTargetWeights(1L, targets("aaa", "0.5", " AAA ", "0.5")))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("duplicate key AAA");
        assertThatThrownBy(() -> service.putTargetWeights(1L, targets("AAA", "1.1")))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("weight out of range for AAA");
        assertThatThrownBy(() -> service.putTargetWeights(1L, targets("AAA", "0.6", "BBB", "0.3")))
                .isInstanceOf(PortfolioRuleViolationException.class).hasMessage("weights must sum to 1");

        verify(targetWeightPort, never()).replace(anyLong(), anyList());
    }

    // --------------------------------------------------------------- rebalance

    @Test
    void rebalanceRejectsAThresholdOutsideZeroToOneHundredBeforeLoadingAnything() {
        assertThatThrownBy(() -> service.rebalance(99L, BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.rebalance(99L, bd("101"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.rebalance(99L, null)).isInstanceOf(IllegalArgumentException.class);

        verify(portfolioPort, never()).findByIdAndUserId(anyLong(), anyString());
    }

    @Test
    void rebalanceMeasuresHoldingsWithinTheInvestedPartAgainstStoredTargets() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "6", "100", "TRY");
        buy(1L, "BBB", "4", "100", "TRY");
        closeAt("AAA", "100");
        closeAt("BBB", "100");
        when(targetWeightPort.findByPortfolioId(1L)).thenReturn(targets("AAA", "0.4", "BBB", "0.4", "CASH", "0.2"));

        RebalanceResult result = service.rebalance(1L, bd("5"));

        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.thresholdPp()).isEqualByComparingTo("5");
        assertThat(result.notes()).contains(
                "cash is not modelled by the ledger; holding gaps are measured within the invested part");
        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("AAA", "BBB", "CASH");
        RebalanceItem aaa = result.items().get(0);
        assertThat(aaa.target()).isEqualByComparingTo("0.5");
        assertThat(aaa.current()).isEqualByComparingTo("0.6");
        assertThat(aaa.gapPp()).isEqualByComparingTo("-10");
        assertThat(aaa.direction()).isEqualTo(RebalanceDirection.REDUCE);
        assertThat(aaa.notionalToClose()).isEqualByComparingTo("-100");
        RebalanceItem bbb = result.items().get(1);
        assertThat(bbb.direction()).isEqualTo(RebalanceDirection.INCREASE);
        assertThat(bbb.notionalToClose()).isEqualByComparingTo("100");
        RebalanceItem cash = result.items().get(2);
        assertThat(cash.target()).isEqualByComparingTo("0.2");
        assertThat(cash.current()).isNull();
        assertThat(cash.gapPp()).isNull();
        assertThat(cash.direction()).isNull();
        assertThat(cash.notionalToClose()).isNull();
    }

    @Test
    void rebalanceUsesTheDefaultPolicyWhenNoTargetsAreStored() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "6", "100", "TRY");
        buy(1L, "BBB", "4", "100", "TRY");
        closeAt("AAA", "100");
        closeAt("BBB", "100");

        RebalanceResult result = service.rebalance(1L, bd("5"));

        assertThat(result.items()).extracting(RebalanceItem::key).containsExactly("AAA", "BBB", "CASH");
        assertThat(result.items().get(0).target()).isEqualByComparingTo("0.5");
        assertThat(result.items().get(2).target()).isEqualByComparingTo("0.05");
        verify(targetWeightPort).findByPortfolioId(1L);
    }

    @Test
    void rebalanceWithAnUnpricedHoldingNullsEveryGap() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "6", "100", "TRY");
        buy(1L, "BBB", "4", "100", "TRY");
        closeAt("AAA", "100");
        when(priceRefresh.getFreshHistory("BBB", "1d", "3mo")).thenThrow(new IllegalStateException("provider down"));

        RebalanceResult result = service.rebalance(1L, bd("5"));

        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.items()).filteredOn(i -> !"CASH".equals(i.key())).hasSize(2).allSatisfy(item -> {
            assertThat(item.target()).isNotNull();
            assertThat(item.current()).isNull();
            assertThat(item.gapPp()).isNull();
            assertThat(item.direction()).isNull();
            assertThat(item.notionalToClose()).isNull();
        });
    }

    @Test
    void rebalanceWithoutHoldingsOrTargetsIsEmpty() {
        portfolio(1L, "TRY");

        RebalanceResult result = service.rebalance(1L, bd("5"));

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
    }
}

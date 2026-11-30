package com.ozkaslibasar.financeproject.domain.service;

import com.ozkaslibasar.financeproject.domain.model.EarningsEvent;
import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.ProviderFetch;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.AssetInfo;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.ValuedHolding;
import com.ozkaslibasar.financeproject.domain.model.risk.AlertSeverity;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceResult;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlertsResult;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelItem;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelsResult;
import com.ozkaslibasar.financeproject.domain.model.risk.StoredStopLevel;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeight;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeightsResult;
import com.ozkaslibasar.financeproject.domain.port.outbound.MarketCalendarPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPinPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.StopLevelPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.TargetWeightPort;
import com.ozkaslibasar.financeproject.domain.service.PortfolioRiskCalculator.PortfolioStops;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Loads portfolio inputs through ports and delegates every rule to {@link PortfolioRiskCalculator}. Holdings are
 * valued by the shared {@link PortfolioSnapshotReader}, with one reader loader per request so each symbol is fetched
 * once. Unknown portfolios raise {@link NoSuchElementException}; invalid parameters raise
 * {@link IllegalArgumentException}; broken stop-level and target-weight rules raise
 * {@link com.ozkaslibasar.financeproject.domain.model.risk.PortfolioRuleViolationException}.
 */
public class PortfolioRiskService {

    static final String USER_ID = PortfolioSnapshotReader.USER_ID;
    static final int MAX_UPCOMING_LIMIT = 50;

    private final PortfolioPort portfolioPort;
    private final PortfolioPinPort pinPort;
    private final StopLevelPort stopLevelPort;
    private final TargetWeightPort targetWeightPort;
    private final MarketCalendarPort marketCalendarPort;
    private final PortfolioSnapshotReader reader;
    private final PortfolioRiskCalculator calculator;
    private final Clock clock;

    public PortfolioRiskService(PortfolioPort portfolioPort, PortfolioPinPort pinPort, StopLevelPort stopLevelPort,
                                TargetWeightPort targetWeightPort, MarketCalendarPort marketCalendarPort,
                                PortfolioSnapshotReader reader, PortfolioRiskCalculator calculator, Clock clock) {
        this.portfolioPort = portfolioPort;
        this.pinPort = pinPort;
        this.stopLevelPort = stopLevelPort;
        this.targetWeightPort = targetWeightPort;
        this.marketCalendarPort = marketCalendarPort;
        this.reader = reader;
        this.calculator = calculator;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ stops

    /** The stored stop levels of one portfolio, evaluated against the newest closes of its open holdings. */
    public StopLevelsResult stopLevels(long portfolioId) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        Instant now = clock.instant();
        PortfolioSnapshot snapshot = reader.snapshot(portfolio, reader.newLoader(), now);
        List<StoredStopLevel> levels = stopLevelPort.findByPortfolioId(portfolioId);
        return calculator.stopLevels(List.of(stops(portfolio, snapshot, levels)), now);
    }

    /**
     * Replaces both levels of one open position ({@code null} clears a level) and answers with the stop-loss item
     * when one is set, otherwise the take-profit item.
     *
     * @throws com.ozkaslibasar.financeproject.domain.model.risk.PortfolioRuleViolationException when no level is
     *         given, a level is not positive or the symbol is not an open position
     */
    public StopLevelItem putStopLevel(long portfolioId, String symbol, BigDecimal stopLoss, BigDecimal takeProfit) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        PortfolioSnapshot snapshot = reader.snapshot(portfolio, reader.newLoader(), clock.instant());
        StoredStopLevel row = calculator.validateStopLevel(portfolioId, symbol, stopLoss, takeProfit, snapshot);
        stopLevelPort.upsert(row);
        return calculator.primaryStopItem(stops(portfolio, snapshot, List.of(row)), row.symbol());
    }

    /** Removes the stored levels of one symbol; idempotent when nothing is stored. */
    public void deleteStopLevel(long portfolioId, String symbol) {
        requirePortfolio(portfolioId);
        stopLevelPort.delete(portfolioId, PortfolioRiskCalculator.normalizeKey(symbol));
    }

    /**
     * The most urgent stop levels across the user's portfolios (pinned ones only when {@code pinnedOnly}), cut to
     * {@code limit} after ordering. Status and notes describe the whole uncut set.
     *
     * @throws IllegalArgumentException unless {@code 1 <= limit <= 50}
     */
    public StopLevelsResult upcomingStopLevels(boolean pinnedOnly, int limit) {
        if (limit < 1 || limit > MAX_UPCOMING_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_UPCOMING_LIMIT);
        }
        Instant now = clock.instant();
        Set<Long> pinned = pinnedOnly ? pinPort.findPinnedIds(USER_ID) : Set.of();
        List<Portfolio> matching = portfolioPort.findByUserId(USER_ID).stream()
                .filter(p -> !pinnedOnly || pinned.contains(p.id()))
                .sorted(Comparator.comparing(Portfolio::id))
                .toList();
        if (matching.isEmpty()) {
            return calculator.stopLevels(List.of(), now);
        }
        Map<Long, List<StoredStopLevel>> levelsByPortfolio = stopLevelPort
                .findByPortfolioIds(matching.stream().map(Portfolio::id).toList()).stream()
                .collect(Collectors.groupingBy(StoredStopLevel::portfolioId));
        PortfolioSnapshotReader.Loader loader = reader.newLoader();
        List<PortfolioStops> inputs = matching.stream()
                .map(p -> stops(p, reader.snapshot(p, loader, now), levelsByPortfolio.getOrDefault(p.id(), List.of())))
                .toList();
        return calculator.stopLevels(inputs, now).withItemLimit(limit);
    }

    // ------------------------------------------------------------------ alerts

    /**
     * Applies the risk policy to one portfolio. {@code severityOrNull} filters {@code items} only; the counts
     * always cover every alert. A failed earnings fetch skips that rule and downgrades an AVAILABLE status.
     */
    public RiskAlertsResult riskAlerts(long portfolioId, AlertSeverity severityOrNull) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        Instant now = clock.instant();
        PortfolioSnapshot snapshot = reader.snapshot(portfolio, reader.newLoader(), now);
        PortfolioStops input = stops(portfolio, snapshot, stopLevelPort.findByPortfolioId(portfolioId));
        Map<String, AssetInfo> info = snapshot.holdings().isEmpty() ? Map.of() : reader.assetInfo(snapshot);
        List<EarningsEvent> earnings = snapshot.holdings().isEmpty() ? List.of() : earningsOrNull(snapshot);
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        return calculator.riskAlerts(input, info, earnings, severityOrNull, today);
    }

    /**
     * The earnings of the open symbols. OK gives the data and EMPTY gives an empty list (the calendar answered
     * that nothing is due). Every other outcome, a null answer and a thrown exception give {@code null}: the
     * fetch failed and the rule is skipped, never read as "no earnings".
     */
    private List<EarningsEvent> earningsOrNull(PortfolioSnapshot snapshot) {
        List<String> symbols = snapshot.holdings().stream().map(ValuedHolding::symbol).distinct().sorted().toList();
        try {
            ProviderFetch<List<EarningsEvent>> fetch = marketCalendarPort.fetchEarningsResult(symbols);
            if (fetch == null) {
                return null;
            }
            return switch (fetch.outcome()) {
                case OK -> fetch.data();
                case EMPTY -> List.of();
                default -> null;
            };
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ----------------------------------------------------------------- targets

    /** The stored target weights, or the default policy (equal weight plus 5 % cash) when none are stored. */
    public TargetWeightsResult targetWeights(long portfolioId) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        Instant now = clock.instant();
        List<TargetWeight> stored = targetWeightPort.findByPortfolioId(portfolioId);
        PortfolioSnapshot snapshot = stored.isEmpty()
                ? reader.snapshot(portfolio, reader.newLoader(), now) : currencyOnlySnapshot(portfolio, now);
        return calculator.targetWeights(snapshot, stored, now);
    }

    /**
     * Replaces all stored target weights and answers like {@link #targetWeights(long)}.
     *
     * @throws com.ozkaslibasar.financeproject.domain.model.risk.PortfolioRuleViolationException when the targets are
     *         empty, a key is invalid or duplicated, a weight is out of range or the weights do not sum to 1
     */
    public TargetWeightsResult putTargetWeights(long portfolioId, List<TargetWeight> targets) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        List<TargetWeight> validated = calculator.validateTargets(targets);
        targetWeightPort.replace(portfolioId, validated);
        Instant now = clock.instant();
        return calculator.targetWeights(currencyOnlySnapshot(portfolio, now), validated, now);
    }

    // --------------------------------------------------------------- rebalance

    /**
     * Compares the target weights (stored, else the default policy) with the current weights of the open
     * holdings. No quantity is computed and no order is created.
     *
     * @throws IllegalArgumentException unless {@code 0 < thresholdPp <= 100}
     */
    public RebalanceResult rebalance(long portfolioId, BigDecimal thresholdPp) {
        calculator.validateThresholdPp(thresholdPp);
        Portfolio portfolio = requirePortfolio(portfolioId);
        PortfolioSnapshot snapshot = reader.snapshot(portfolio, reader.newLoader(), clock.instant());
        return calculator.rebalance(snapshot, targetWeightPort.findByPortfolioId(portfolioId), thresholdPp);
    }

    // ----------------------------------------------------------------- helpers

    private Portfolio requirePortfolio(long portfolioId) {
        return portfolioPort.findByIdAndUserId(portfolioId, USER_ID)
                .orElseThrow(() -> new NoSuchElementException("Portfolio not found: " + portfolioId));
    }

    private static PortfolioStops stops(Portfolio portfolio, PortfolioSnapshot snapshot, List<StoredStopLevel> levels) {
        return new PortfolioStops(portfolio.id(), portfolio.name(), portfolio.baseCurrency(), snapshot, levels);
    }

    /**
     * A snapshot without holdings or prices, for answers that only need the base currency (stored target weights).
     * It avoids a provider fetch for a response the prices cannot change.
     */
    private static PortfolioSnapshot currencyOnlySnapshot(Portfolio portfolio, Instant now) {
        return new PortfolioSnapshot(AnalyticsStatus.EMPTY, now, portfolio.baseCurrency(), List.of(), List.of(), null,
                null, null, null, null);
    }
}

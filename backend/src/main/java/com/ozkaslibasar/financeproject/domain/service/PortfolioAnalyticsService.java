package com.ozkaslibasar.financeproject.domain.service;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.PortfolioHolding;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationBy;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.AssetInfo;
import com.ozkaslibasar.financeproject.domain.model.analytics.CompositionResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.GainsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsAnalysisResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsSort;
import com.ozkaslibasar.financeproject.domain.model.analytics.MarketScope;
import com.ozkaslibasar.financeproject.domain.model.analytics.MonthlyReturnsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.OverviewResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PinResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSummaryResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.RiskLevelFilter;
import com.ozkaslibasar.financeproject.domain.model.risk.StoredStopLevel;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPinPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.StopLevelPort;
import com.ozkaslibasar.financeproject.domain.service.PortfolioRiskCalculator.PortfolioStops;
import com.ozkaslibasar.financeproject.domain.service.PortfolioRiskCalculator.StopLossCounts;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Loads portfolio inputs through ports and delegates all math to {@link PortfolioAnalyticsCalculator}.
 * Unknown portfolios raise {@link NoSuchElementException}; invalid parameters raise {@link IllegalArgumentException}.
 */
public class PortfolioAnalyticsService {

    static final String USER_ID = PortfolioSnapshotReader.USER_ID;
    static final String MARKET_NOTE = "market scope needs instrument identity, which has no source yet (OQ-2)";
    static final String MIXED_CURRENCY_NOTE = "portfolios use different base currencies; no FX conversion";
    static final String RANGE_CAP_NOTE = "history range capped at 5y";
    private static final int MAX_LIMIT = 200;
    private static final int MAX_MONTHS = 60;
    private static final int MAX_COMPOSITION_MONTHS = 36;
    private static final int MAX_TOP = 10;
    private static final List<String> RANGES = List.of("3mo", "6mo", "1y", "2y", "5y");
    private static final int[] RANGE_MONTHS = {3, 6, 12, 24, 60};

    private final PortfolioPort portfolioPort;
    private final PortfolioTransactionPort transactionPort;
    private final PortfolioPinPort pinPort;
    private final StopLevelPort stopLevelPort;
    private final PortfolioSnapshotReader reader;
    private final PortfolioLedgerService ledger;
    private final PortfolioAnalyticsCalculator calculator;
    private final PortfolioRiskCalculator riskCalculator;
    private final Clock clock;

    public PortfolioAnalyticsService(PortfolioPort portfolioPort, PortfolioTransactionPort transactionPort,
                                     PortfolioPinPort pinPort, StopLevelPort stopLevelPort,
                                     PortfolioSnapshotReader reader, PortfolioLedgerService ledger,
                                     PortfolioAnalyticsCalculator calculator, PortfolioRiskCalculator riskCalculator,
                                     Clock clock) {
        this.portfolioPort = portfolioPort;
        this.transactionPort = transactionPort;
        this.pinPort = pinPort;
        this.stopLevelPort = stopLevelPort;
        this.reader = reader;
        this.ledger = ledger;
        this.calculator = calculator;
        this.riskCalculator = riskCalculator;
        this.clock = clock;
    }

    public OverviewResult overview(MarketScope market, Boolean pinnedOnly, RiskLevelFilter riskLevel,
                                   int limit, int offset) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be >= 0");
        }
        Instant now = clock.instant();
        MarketScope scope = market == null ? MarketScope.ALL : market;
        if (scope != MarketScope.ALL || riskLevel != null) {
            List<String> notes = new ArrayList<>();
            if (scope != MarketScope.ALL) {
                notes.add(MARKET_NOTE);
            }
            if (riskLevel != null) {
                notes.add(PortfolioRiskCalculator.RISK_LEVEL_FILTER_NOTE);
            }
            return new OverviewResult(AnalyticsStatus.UNAVAILABLE, now, null, notes, 0, List.of(),
                    new OverviewResult.Aggregate(0, null, null, null, null));
        }

        Set<Long> pinned = pinPort.findPinnedIds(USER_ID);
        List<Portfolio> matching = portfolioPort.findByUserId(USER_ID).stream()
                .filter(p -> !Boolean.TRUE.equals(pinnedOnly) || pinned.contains(p.id()))
                .sorted(Comparator.comparing((Portfolio p) -> !pinned.contains(p.id())).thenComparing(Portfolio::id))
                .toList();
        if (matching.isEmpty()) {
            return new OverviewResult(AnalyticsStatus.EMPTY, now, null, List.of(), 0, List.of(),
                    new OverviewResult.Aggregate(0, null, null, null, 0));
        }

        Map<Long, List<StoredStopLevel>> stopLevels = stopLevelPort
                .findByPortfolioIds(matching.stream().map(Portfolio::id).toList()).stream()
                .collect(Collectors.groupingBy(StoredStopLevel::portfolioId));
        PortfolioSnapshotReader.Loader loader = reader.newLoader();
        List<OverviewResult.Card> cards = new ArrayList<>();
        Instant newestObservation = null;
        BigDecimal valueSum = BigDecimal.ZERO;
        BigDecimal dayChangeSum = BigDecimal.ZERO;
        boolean valueComplete = true;
        boolean dayChangeComplete = true;
        AnalyticsStatus worst = AnalyticsStatus.AVAILABLE;
        int criticalRiskCount = 0;
        int unevaluableStops = 0;
        for (Portfolio portfolio : matching) {
            PortfolioSnapshot snapshot = reader.snapshot(portfolio, loader, now);
            StopLossCounts stops = riskCalculator.stopLossCounts(new PortfolioStops(portfolio.id(), portfolio.name(),
                    portfolio.baseCurrency(), snapshot, stopLevels.getOrDefault(portfolio.id(), List.of())));
            criticalRiskCount += stops.breached() > 0 ? 1 : 0;
            unevaluableStops += stops.unevaluable();
            boolean anyPriced = snapshot.holdings().stream().anyMatch(h -> h.priced());
            if (anyPriced && (newestObservation == null || snapshot.asOf().isAfter(newestObservation))) {
                newestObservation = snapshot.asOf();
            }
            cards.add(card(portfolio, snapshot, pinned.contains(portfolio.id())));
            if (snapshot.status() == AnalyticsStatus.PARTIAL && worst == AnalyticsStatus.AVAILABLE) {
                worst = AnalyticsStatus.PARTIAL;
            } else if (snapshot.status() == AnalyticsStatus.UNAVAILABLE) {
                worst = AnalyticsStatus.UNAVAILABLE;
            }
            if (snapshot.status() == AnalyticsStatus.EMPTY) {
                continue; // nothing held contributes nothing
            }
            if (snapshot.value() == null) {
                valueComplete = false;
            } else {
                valueSum = valueSum.add(snapshot.value());
            }
            if (snapshot.dayChange() == null) {
                dayChangeComplete = false;
            } else {
                dayChangeSum = dayChangeSum.add(snapshot.dayChange());
            }
        }

        Set<String> currencies = new LinkedHashSet<>();
        matching.forEach(p -> currencies.add(p.baseCurrency() == null ? null : p.baseCurrency().toUpperCase(Locale.ROOT)));
        boolean singleCurrency = currencies.size() == 1;
        List<String> notes = new ArrayList<>();
        if (!singleCurrency) {
            notes.add(MIXED_CURRENCY_NOTE);
        }
        BigDecimal value = singleCurrency && valueComplete ? valueSum.setScale(4, RoundingMode.HALF_UP) : null;
        BigDecimal dayChange = singleCurrency && dayChangeComplete && value != null
                ? dayChangeSum.setScale(4, RoundingMode.HALF_UP) : null;
        BigDecimal dayChangePct = null;
        if (value != null && dayChange != null) {
            BigDecimal previous = value.subtract(dayChange);
            dayChangePct = previous.signum() == 0 ? null : dayChange.divide(previous, 6, RoundingMode.HALF_UP);
        }
        if (singleCurrency && (value == null || dayChange == null)) {
            long notFullyPriced = cards.stream().filter(c -> c.status() != AnalyticsStatus.EMPTY)
                    .filter(c -> c.value() == null || c.dayChange() == null).count();
            if (notFullyPriced > 0) {
                notes.add("aggregate unavailable: " + notFullyPriced + " portfolio(s) not fully priced");
            }
        }
        if (unevaluableStops > 0) {
            notes.add(PortfolioRiskCalculator.criticalRiskNote(unevaluableStops));
        }
        int from = Math.min(offset, cards.size());
        int to = Math.min(from + limit, cards.size());
        return new OverviewResult(worst, newestObservation != null ? newestObservation : now,
                singleCurrency ? currencies.iterator().next() : null, notes, matching.size(),
                cards.subList(from, to),
                new OverviewResult.Aggregate(matching.size(), value, dayChange, dayChangePct, criticalRiskCount));
    }

    public PinResult setPinned(long portfolioId, boolean pinned) {
        if (!pinPort.setPinned(portfolioId, USER_ID, pinned)) {
            throw new NoSuchElementException("Portfolio not found: " + portfolioId);
        }
        return new PinResult(portfolioId, pinned);
    }

    public PortfolioSummaryResult summary(long portfolioId) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        List<PortfolioTransaction> transactions = transactionPort.findByPortfolioIdAndUserId(portfolioId, USER_ID);
        PortfolioSnapshot snapshot = reader.snapshot(portfolio, transactions, reader.newLoader(), clock.instant());
        BigDecimal realized = calculator.realizedPnlYtd(transactions, LocalDate.now(clock.withZone(ZoneOffset.UTC)));
        return new PortfolioSummaryResult(snapshot, realized);
    }

    public AllocationResult allocation(long portfolioId, AllocationBy by) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        PortfolioSnapshot snapshot = reader.snapshot(portfolio, reader.newLoader(), clock.instant());
        Map<String, AssetInfo> info = by == AllocationBy.SECTOR ? reader.assetInfo(snapshot) : Map.of();
        return calculator.allocation(snapshot, by, info);
    }

    public GainsResult gains(long portfolioId) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        return calculator.gains(reader.snapshot(portfolio, reader.newLoader(), clock.instant()));
    }

    public HoldingsAnalysisResult holdingsAnalysis(long portfolioId, HoldingsSort sort) {
        Portfolio portfolio = requirePortfolio(portfolioId);
        List<PortfolioTransaction> transactions = transactionPort.findByPortfolioIdAndUserId(portfolioId, USER_ID);
        PortfolioSnapshotReader.Loader loader = reader.newLoader();
        PortfolioSnapshot snapshot = reader.snapshot(portfolio, transactions, loader, clock.instant());

        LocalDate then = calculator.oneMonthAgo(snapshot);
        List<PortfolioHolding> heldThen = then == null ? List.of()
                : ledger.calculateHoldingsByDate(transactions, List.of(then)).getOrDefault(then, List.of());
        Map<String, PriceSeries> seriesThen = new HashMap<>();
        for (PortfolioHolding held : heldThen) {
            seriesThen.put(held.symbol(),
                    loader.series(held.symbol(), held.currency(), PortfolioSnapshotReader.SNAPSHOT_RANGE));
        }
        return calculator.holdingsAnalysis(snapshot, heldThen, seriesThen, reader.assetInfo(snapshot), sort);
    }

    public MonthlyReturnsResult monthlyReturns(long portfolioId, int months) {
        if (months < 1 || months > MAX_MONTHS) {
            throw new IllegalArgumentException("months must be between 1 and " + MAX_MONTHS);
        }
        Portfolio portfolio = requirePortfolio(portfolioId);
        List<PortfolioTransaction> transactions = transactionPort.findByPortfolioIdAndUserId(portfolioId, USER_ID);
        String range = rangeCovering(months + 1);
        Map<String, PriceSeries> series = transactionSeries(transactions, range);
        MonthlyReturnsResult result =
                calculator.monthlyReturns(portfolio.baseCurrency(), transactions, series, months, clock.instant());
        if (months + 1 <= MAX_MONTHS) {
            return result;
        }
        List<String> notes = new ArrayList<>(result.notes());
        notes.add(RANGE_CAP_NOTE);
        return new MonthlyReturnsResult(result.status(), result.asOf(), result.currency(), notes, result.items(),
                result.positiveMonths(), result.best(), result.worst());
    }

    public CompositionResult compositionHistory(long portfolioId, int months, int top) {
        if (months < 1 || months > MAX_COMPOSITION_MONTHS) {
            throw new IllegalArgumentException("months must be between 1 and " + MAX_COMPOSITION_MONTHS);
        }
        if (top < 1 || top > MAX_TOP) {
            throw new IllegalArgumentException("top must be between 1 and " + MAX_TOP);
        }
        Portfolio portfolio = requirePortfolio(portfolioId);
        List<PortfolioTransaction> transactions = transactionPort.findByPortfolioIdAndUserId(portfolioId, USER_ID);
        Map<String, PriceSeries> series = transactionSeries(transactions, rangeCovering(months + 1));
        return calculator.compositionHistory(portfolio.baseCurrency(), transactions, series, months, top,
                clock.instant());
    }

    // ------------------------------------------------------------------ helpers

    private Portfolio requirePortfolio(long portfolioId) {
        return portfolioPort.findByIdAndUserId(portfolioId, USER_ID)
                .orElseThrow(() -> new NoSuchElementException("Portfolio not found: " + portfolioId));
    }

    private OverviewResult.Card card(Portfolio portfolio, PortfolioSnapshot snapshot, boolean pinned) {
        boolean pricingComplete = snapshot.status() == AnalyticsStatus.AVAILABLE
                || snapshot.status() == AnalyticsStatus.EMPTY;
        return new OverviewResult.Card(portfolio.id(), portfolio.name(), portfolio.baseCurrency(), pinned,
                snapshot.status(), snapshot.holdings().size(), snapshot.value(), snapshot.dayChange(),
                snapshot.dayChangePct(), snapshot.unrealizedPnlPct(), null, null, pricingComplete);
    }

    private Map<String, PriceSeries> transactionSeries(List<PortfolioTransaction> transactions, String range) {
        return transactionSeries(reader.newLoader(), transactions, range);
    }

    /**
     * The price series of every symbol the transactions trade in, loaded through {@code loader} (so one provider
     * fetch per symbol and range). A symbol takes the currency of its first trade-like transaction.
     */
    static Map<String, PriceSeries> transactionSeries(PortfolioSnapshotReader.Loader loader,
                                                      List<PortfolioTransaction> transactions, String range) {
        Map<String, String> currencyBySymbol = new HashMap<>();
        for (PortfolioTransaction t : transactions) {
            if (isTradeLike(t)) {
                currencyBySymbol.putIfAbsent(t.symbol(), t.currency());
            }
        }
        Map<String, PriceSeries> series = new HashMap<>();
        currencyBySymbol.forEach((symbol, currency) -> series.put(symbol, loader.series(symbol, currency, range)));
        return series;
    }

    /**
     * A BUY, SELL or DIVIDEND with a symbol: the transactions whose currency labels the price series of their symbol.
     * Shared with {@link ComparisonService}, whose {@code ALL} check must look at exactly the transactions that
     * {@link #transactionSeries} reads.
     */
    static boolean isTradeLike(PortfolioTransaction t) {
        boolean tradeLike = t.action() == PortfolioTransactionAction.BUY
                || t.action() == PortfolioTransactionAction.SELL
                || t.action() == PortfolioTransactionAction.DIVIDEND;
        return tradeLike && t.symbol() != null && !t.symbol().isBlank();
    }

    /** The smallest supported range spanning {@code months} months; 5y when longer. */
    static String rangeCovering(int months) {
        for (int i = 0; i < RANGES.size(); i++) {
            if (months <= RANGE_MONTHS[i]) {
                return RANGES.get(i);
            }
        }
        return RANGES.get(RANGES.size() - 1);
    }
}

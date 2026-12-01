package com.ozkaslibasar.financeproject.domain.service;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.DailyReturnSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.model.comparison.BenchmarksResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparableRef;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonMetricsResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonPeriod;
import com.ozkaslibasar.financeproject.domain.model.comparison.CorrelationMatrixResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.EntitySeries;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnWindow;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnsHeatmapResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskFreeRate;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskReturnResult;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;

/**
 * Loads portfolio inputs through ports and delegates every calculation to {@link ComparisonCalculator}. Refs are
 * parsed first, so a bad parameter raises {@link IllegalArgumentException} before any port is called, and an unknown
 * portfolio raises {@link NoSuchElementException} before any price is fetched.
 *
 * <p>One request shares one price loader (one provider fetch per symbol, at the range that covers the longest window
 * of the request) and one anchor date: the newest close among the symbols the requested portfolio entities ever
 * bought. Trade dates never move the anchor. Every distinct ref is computed once and reused in request order. A
 * computed entity whose own newest close is before the anchor keeps its values and carries a note with both dates.
 *
 * <p>An entity that cannot be computed is not left to the calculator: a benchmark, an {@code ALL} over different
 * base currencies or over a symbol recorded in several currencies, and a portfolio none of whose bought symbols has
 * any close are {@code UNAVAILABLE} with their reason, and a portfolio (or {@code ALL}) that never bought anything is
 * {@code EMPTY}. Their values stay unknown; nothing is estimated.
 */
public class ComparisonService {

    static final String USER_ID = PortfolioSnapshotReader.USER_ID;
    static final String ALL_LABEL = "Toplam portföy";
    static final String BENCHMARKS_NOTE = "no benchmark has an approved data source (UI2-Q8)";

    private static final String DEFAULT_WINDOWS = "1D,1W,1M,3M,1Y";
    private static final int MATRIX_MONTHS = 12;
    /** Earlier than any trade, so every trade date of a series without closes yields its unpriced notes. */
    private static final LocalDate BEGINNING = LocalDate.MIN;

    private final PortfolioPort portfolioPort;
    private final PortfolioTransactionPort transactionPort;
    private final PortfolioSnapshotReader reader;
    private final PortfolioAnalyticsCalculator analytics;
    private final ComparisonCalculator calculator;
    private final Map<String, RiskFreeRate> riskFree;
    private final Clock clock;

    /**
     * @param riskFree annual risk-free rates by upper-case currency code; may be empty, never replaced by a default
     */
    public ComparisonService(PortfolioPort portfolioPort, PortfolioTransactionPort transactionPort,
                             PortfolioSnapshotReader reader, PortfolioAnalyticsCalculator analytics,
                             ComparisonCalculator calculator, Map<String, RiskFreeRate> riskFree, Clock clock) {
        this.portfolioPort = portfolioPort;
        this.transactionPort = transactionPort;
        this.reader = reader;
        this.analytics = analytics;
        this.calculator = calculator;
        this.riskFree = riskFree == null ? Map.of() : Map.copyOf(riskFree);
        this.clock = clock;
    }

    // ------------------------------------------------------------ use cases

    /** The benchmark catalogue: empty while no benchmark has an approved data source. */
    public BenchmarksResult benchmarks() {
        return new BenchmarksResult(AnalyticsStatus.UNAVAILABLE, clock.instant(), null, List.of(BENCHMARKS_NOTE),
                List.of());
    }

    /**
     * Side-by-side metrics of two entities. {@code period} defaults to {@code 1Y}.
     *
     * @throws IllegalArgumentException for an invalid ref or period
     * @throws NoSuchElementException for an unknown portfolio
     */
    public ComparisonMetricsResult metrics(String a, String b, String period) {
        ComparableRef refA = ComparableRef.parse(a);
        ComparableRef refB = ComparableRef.parse(b);
        ComparisonPeriod window = parsePeriod(period);
        Prepared prepared = prepare(List.of(refA, refB), window.months(), window::start);
        return calculator.metrics(prepared.entity(refA), prepared.entity(refB), window, prepared.anchor(), riskFree,
                prepared.now());
    }

    /**
     * Pearson correlation of the daily returns of 1 to 10 entities over the one-year window.
     *
     * @throws IllegalArgumentException for an invalid ref or a list of another size
     * @throws NoSuchElementException for an unknown portfolio
     */
    public CorrelationMatrixResult correlationMatrix(String refs) {
        List<ComparableRef> parsed = ComparableRef.parseList(refs);
        Prepared prepared = prepare(parsed, MATRIX_MONTHS, anchor -> anchor.minusYears(1));
        return calculator.correlation(prepared.entities(parsed), prepared.anchor(), prepared.now());
    }

    /**
     * One volatility and period return point per entity. {@code period} defaults to {@code 1Y}.
     *
     * @throws IllegalArgumentException for an invalid ref or period, or a list of another size
     * @throws NoSuchElementException for an unknown portfolio
     */
    public RiskReturnResult riskReturn(String refs, String period) {
        List<ComparableRef> parsed = ComparableRef.parseList(refs);
        ComparisonPeriod window = parsePeriod(period);
        Prepared prepared = prepare(parsed, window.months(), window::start);
        return calculator.riskReturn(prepared.entities(parsed), window, prepared.anchor(), prepared.now());
    }

    /**
     * Period returns per entity and window. {@code windowsOrNull} is a comma-separated list of windows and defaults
     * to {@code 1D,1W,1M,3M,1Y}.
     *
     * @throws IllegalArgumentException for an invalid ref or window, or a list of another size
     * @throws NoSuchElementException for an unknown portfolio
     */
    public ReturnsHeatmapResult heatmap(String refs, String windowsOrNull) {
        List<ComparableRef> parsed = ComparableRef.parseList(refs);
        List<ReturnWindow> windows = parseWindows(windowsOrNull);
        int months = windows.stream().mapToInt(ComparisonService::lookbackMonths).max().orElseThrow();
        Prepared prepared = prepare(parsed, months, anchor -> windows.stream().map(w -> w.start(anchor))
                .min(Comparator.naturalOrder()).orElseThrow());
        return calculator.heatmap(prepared.entities(parsed), windows, prepared.anchor(), prepared.now());
    }

    // ------------------------------------------------------------- parameters

    private static ComparisonPeriod parsePeriod(String period) {
        return period == null || period.isBlank() ? ComparisonPeriod.Y1 : ComparisonPeriod.fromCode(period);
    }

    private static List<ReturnWindow> parseWindows(String windowsOrNull) {
        String csv = windowsOrNull == null || windowsOrNull.isBlank() ? DEFAULT_WINDOWS : windowsOrNull;
        List<ReturnWindow> windows = new ArrayList<>();
        for (String item : csv.split(",", -1)) {
            windows.add(ReturnWindow.fromCode(item.trim()));
        }
        return windows;
    }

    /** Whole months of history a window needs before the anchor. */
    private static int lookbackMonths(ReturnWindow window) {
        return switch (window) {
            case D1, W1, M1 -> 1;
            case M3 -> 3;
            case M6 -> 6;
            case Y1, YTD -> MATRIX_MONTHS;
        };
    }

    // ------------------------------------------------------- loading entities

    /** The entities of a request by ref, and the anchor and clock reading they were computed with. */
    private record Prepared(Map<ComparableRef, EntitySeries> byRef, LocalDate anchor, Instant now) {

        EntitySeries entity(ComparableRef ref) {
            return byRef.get(ref);
        }

        List<EntitySeries> entities(List<ComparableRef> refs) {
            return refs.stream().map(byRef::get).toList();
        }
    }

    /** What a ref resolved to before any price is loaded: a final entity, or transactions to compute one from. */
    private record Resolved(ComparableRef ref, String label, String currency, List<PortfolioTransaction> transactions,
                            EntitySeries fixed) {

        static Resolved ready(EntitySeries entity) {
            return new Resolved(entity.ref(), entity.label(), entity.currency(), List.of(), entity);
        }
    }

    /**
     * Resolves every distinct ref (so an unknown portfolio fails before any price fetch), loads the prices once and
     * computes the entities against one anchor.
     *
     * @param months the longest look-back of the request in months; the price range covers one month more
     * @param fromOf the earliest window start the request needs, for an anchor
     */
    private Prepared prepare(List<ComparableRef> refs, int months, UnaryOperator<LocalDate> fromOf) {
        Instant now = clock.instant();
        Map<Long, List<PortfolioTransaction>> transactionCache = new HashMap<>();
        Map<ComparableRef, Resolved> resolved = new LinkedHashMap<>();
        for (ComparableRef ref : new LinkedHashSet<>(refs)) {
            resolved.put(ref, resolve(ref, transactionCache));
        }

        PortfolioSnapshotReader.Loader loader = reader.newLoader();
        String range = PortfolioAnalyticsService.rangeCovering(months + 1);
        Map<ComparableRef, Map<String, PriceSeries>> seriesByRef = new HashMap<>();
        LocalDate anchor = null;
        for (Resolved entity : resolved.values()) {
            if (entity.fixed() != null) {
                continue;
            }
            Map<String, PriceSeries> series =
                    PortfolioAnalyticsService.transactionSeries(loader, entity.transactions(), range);
            seriesByRef.put(entity.ref(), series);
            LocalDate newest = newestClose(entity.transactions(), series);
            if (newest != null && (anchor == null || newest.isAfter(anchor))) {
                anchor = newest;
            }
        }

        Map<ComparableRef, EntitySeries> byRef = new LinkedHashMap<>();
        LocalDate from = anchor == null ? null : fromOf.apply(anchor);
        for (Resolved entity : resolved.values()) {
            if (entity.fixed() != null) {
                byRef.put(entity.ref(), entity.fixed());
                continue;
            }
            Map<String, PriceSeries> series = seriesByRef.get(entity.ref());
            LocalDate newest = newestClose(entity.transactions(), series);
            if (newest == null) {
                byRef.put(entity.ref(), unpriced(entity, series, now));
                continue;
            }
            DailyReturnSeries returns =
                    analytics.dailyReturns(entity.currency(), entity.transactions(), series, from, now);
            // The values stay: a market holiday leaves a gap that does not change a window return. The note only
            // tells that this entity has nothing after its last close while others reach the anchor.
            List<String> notes = newest.isBefore(anchor)
                    ? List.of(entity.ref() + ": prices end on " + newest + ", before the anchor " + anchor)
                    : List.of();
            byRef.put(entity.ref(),
                    new EntitySeries(entity.ref(), entity.label(), entity.currency(), returns, null, notes));
        }
        // The calculator trusts the anchor. Without any close every computed entity is already fixed above and the
        // calculator never reads the anchor, so the date of the request stands in.
        LocalDate calculationAnchor = anchor != null ? anchor : LocalDate.ofInstant(now, ZoneOffset.UTC);
        return new Prepared(byRef, calculationAnchor, now);
    }

    private Resolved resolve(ComparableRef ref, Map<Long, List<PortfolioTransaction>> transactionCache) {
        return switch (ref.kind()) {
            case BENCHMARK -> Resolved.ready(EntitySeries.benchmark(ref));
            case PORTFOLIO -> {
                Portfolio portfolio = portfolioPort.findByIdAndUserId(ref.portfolioId(), USER_ID)
                        .orElseThrow(() -> new NoSuchElementException("Portfolio not found: " + ref.portfolioId()));
                yield computed(ref, portfolio.name(), portfolio.baseCurrency(),
                        transactionsOf(portfolio, transactionCache));
            }
            case ALL -> resolveAll(transactionCache);
        };
    }

    private Resolved resolveAll(Map<Long, List<PortfolioTransaction>> transactionCache) {
        List<Portfolio> all = portfolioPort.findByUserId(USER_ID).stream()
                .sorted(Comparator.comparing(Portfolio::id)).toList();
        if (all.isEmpty()) {
            return Resolved.ready(new EntitySeries(ComparableRef.ALL, ALL_LABEL, null, null, AnalyticsStatus.EMPTY,
                    List.of()));
        }
        Set<String> currencies = new LinkedHashSet<>();
        all.forEach(portfolio -> currencies.add(portfolio.baseCurrency()));
        if (currencies.size() > 1) {
            return Resolved.ready(new EntitySeries(ComparableRef.ALL, ALL_LABEL, null, null,
                    AnalyticsStatus.UNAVAILABLE, List.of(PortfolioAnalyticsService.MIXED_CURRENCY_NOTE)));
        }
        List<PortfolioTransaction> combined = new ArrayList<>();
        all.forEach(portfolio -> combined.addAll(transactionsOf(portfolio, transactionCache)));
        List<String> severalCurrencies = severalCurrencyNotes(combined);
        if (!severalCurrencies.isEmpty()) {
            return Resolved.ready(new EntitySeries(ComparableRef.ALL, ALL_LABEL, null, null,
                    AnalyticsStatus.UNAVAILABLE, severalCurrencies));
        }
        return computed(ComparableRef.ALL, ALL_LABEL, currencies.iterator().next(), combined);
    }

    /**
     * One note per symbol that the trade-like transactions record in more than one currency, symbols in alphabetical
     * order. A symbol takes the currency of its first transaction, which in {@code ALL} would depend on the order of
     * the portfolio ids, so {@code ALL} is not computed when any symbol has two. Symbols and currencies are compared
     * upper-cased; a note spells the symbol as its first transaction does and lists the currencies sorted.
     */
    private static List<String> severalCurrencyNotes(List<PortfolioTransaction> transactions) {
        Map<String, String> spelling = new HashMap<>();
        Map<String, Set<String>> currenciesBySymbol = new TreeMap<>();
        for (PortfolioTransaction t : transactions) {
            if (PortfolioAnalyticsService.isTradeLike(t)) {
                String key = t.symbol().toUpperCase(Locale.ROOT);
                spelling.putIfAbsent(key, t.symbol());
                currenciesBySymbol.computeIfAbsent(key, k -> new TreeSet<>())
                        .add(t.currency().toUpperCase(Locale.ROOT));
            }
        }
        List<String> notes = new ArrayList<>();
        currenciesBySymbol.forEach((key, currencies) -> {
            if (currencies.size() > 1) {
                notes.add(spelling.get(key) + ": recorded in several currencies (" + String.join(", ", currencies)
                        + "); no FX conversion");
            }
        });
        return notes;
    }

    private List<PortfolioTransaction> transactionsOf(Portfolio portfolio,
                                                      Map<Long, List<PortfolioTransaction>> transactionCache) {
        return transactionCache.computeIfAbsent(portfolio.id(),
                id -> transactionPort.findByPortfolioIdAndUserId(id, USER_ID));
    }

    /** A portfolio-like entity: EMPTY when it never bought anything, otherwise to be computed from its transactions. */
    private static Resolved computed(ComparableRef ref, String label, String currency,
                                     List<PortfolioTransaction> transactions) {
        if (boughtSymbols(transactions).isEmpty()) {
            return Resolved.ready(new EntitySeries(ref, label, currency, null, AnalyticsStatus.EMPTY, List.of()));
        }
        return new Resolved(ref, label, currency, transactions, null);
    }

    /**
     * An entity none of whose bought symbols has a close cannot have a return on any day. It is UNAVAILABLE with the
     * unpriced notes of the daily return series, naming the entity so the reason survives in a multi-entity answer.
     */
    private EntitySeries unpriced(Resolved entity, Map<String, PriceSeries> series, Instant now) {
        List<String> notes = new ArrayList<>(
                analytics.dailyReturns(entity.currency(), entity.transactions(), series, BEGINNING, now).notes());
        if (notes.isEmpty()) {
            boughtSymbols(entity.transactions()).forEach(symbol -> notes.add(symbol + ": no price history"));
        }
        List<String> named = notes.stream().map(note -> entity.ref() + ": " + note).toList();
        return new EntitySeries(entity.ref(), entity.label(), entity.currency(), null, AnalyticsStatus.UNAVAILABLE,
                named);
    }

    // ---------------------------------------------------------------- helpers

    /** The symbols ever bought by the active transactions, in order. */
    private static Set<String> boughtSymbols(List<PortfolioTransaction> transactions) {
        Set<String> symbols = new TreeSet<>();
        for (PortfolioTransaction t : transactions) {
            if (t.voidedAt() == null && t.action() == PortfolioTransactionAction.BUY && t.symbol() != null) {
                symbols.add(t.symbol());
            }
        }
        return symbols;
    }

    /** The newest close date among the bought symbols; null when none of them has any close. */
    private static LocalDate newestClose(List<PortfolioTransaction> transactions, Map<String, PriceSeries> series) {
        LocalDate newest = null;
        for (String symbol : boughtSymbols(transactions)) {
            PriceSeries priceSeries = series.get(symbol);
            LocalDate last = priceSeries == null ? null : priceSeries.lastDate();
            if (last != null && (newest == null || last.isAfter(newest))) {
                newest = last;
            }
        }
        return newest;
    }
}

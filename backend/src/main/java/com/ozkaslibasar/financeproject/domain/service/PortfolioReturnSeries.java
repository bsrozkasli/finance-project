package com.ozkaslibasar.financeproject.domain.service;

import com.ozkaslibasar.financeproject.domain.model.PortfolioHolding;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.CompositionResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.DailyReturnSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.MonthlyReturnsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Daily valuation, time-weighted (sleeve) returns and composition history over prepared price series. */
final class PortfolioReturnSeries {

    static final String OTHERS_KEY = "OTHERS";
    private static final MathContext MC = new MathContext(24, RoundingMode.HALF_UP);

    private final PortfolioLedgerService ledger;

    PortfolioReturnSeries(PortfolioLedgerService ledger) {
        this.ledger = ledger;
    }

    MonthlyReturnsResult monthlyReturns(String base, List<PortfolioTransaction> transactions,
                                        Map<String, PriceSeries> series, int months, Instant now) {
        List<PortfolioTransaction> active = active(transactions);
        if (active.isEmpty()) {
            return new MonthlyReturnsResult(AnalyticsStatus.EMPTY, now, base, List.of(), List.of(), 0, null, null);
        }
        Set<String> heldEver = heldSymbols(active);
        LocalDate last = lastDate(heldEver, series);
        int span = Math.max(months, 1);
        YearMonth first = YearMonth.from(last == null ? LocalDate.ofInstant(now, ZoneOffset.UTC) : last)
                .minusMonths(span - 1L);
        Map<YearMonth, BigDecimal> product = new HashMap<>();
        Set<YearMonth> touched = new TreeSet<>();
        Set<YearMonth> invalid = new TreeSet<>();
        Set<String> notes = new TreeSet<>();
        Map<String, LocalDate> noClose = new HashMap<>();
        List<String> undefined = new ArrayList<>();
        if (last == null) {
            heldEver.forEach(symbol -> notes.add(unpricedNote(symbol, series.get(symbol), base)));
        } else {
            TreeSet<LocalDate> dates = allDates(active, heldEver, series, last);
            Map<LocalDate, List<PortfolioHolding>> byDate = ledger.calculateHoldingsByDate(active, List.copyOf(dates));
            Map<LocalDate, BigDecimal[]> flows = flows(active);
            BigDecimal previousValue = BigDecimal.ZERO;
            boolean heldPrevious = false;
            for (LocalDate date : dates) {
                List<PortfolioHolding> holdings = byDate.get(date);
                boolean heldNow = !holdings.isEmpty();
                BigDecimal value = value(holdings, date, series, base);
                YearMonth month = YearMonth.from(date);
                if ((heldNow || heldPrevious) && !month.isBefore(first)) {
                    collectUnpriced(holdings, date, series, base, notes, noClose);
                    touched.add(month);
                    BigDecimal[] flow = flows.getOrDefault(date, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                    BigDecimal daily = dailyReturn(previousValue, value, flow[0], flow[1]);
                    if (daily == null) {
                        if (value != null && previousValue != null && undefined.size() < 3) {
                            undefined.add("return undefined on " + date + ": non-positive base");
                        }
                        invalid.add(month);
                    } else {
                        product.merge(month, BigDecimal.ONE.add(daily), (a, b) -> a.multiply(b, MC));
                    }
                }
                previousValue = value;
                heldPrevious = heldNow;
            }
        }

        List<MonthlyReturnsResult.Item> items = new ArrayList<>();
        int positive = 0;
        int available = 0;
        MonthlyReturnsResult.MonthValue best = null;
        MonthlyReturnsResult.MonthValue worst = null;
        for (int i = 0; i < span; i++) {
            YearMonth month = first.plusMonths(i);
            BigDecimal value = null;
            if (touched.contains(month) && !invalid.contains(month)) {
                value = product.get(month).subtract(BigDecimal.ONE).setScale(6, RoundingMode.HALF_UP);
            }
            items.add(new MonthlyReturnsResult.Item(month.toString(), value));
            if (value != null) {
                available++;
                positive += value.signum() > 0 ? 1 : 0;
                if (best == null || value.compareTo(best.value()) > 0) {
                    best = new MonthlyReturnsResult.MonthValue(month.toString(), value);
                }
                if (worst == null || value.compareTo(worst.value()) < 0) {
                    worst = new MonthlyReturnsResult.MonthValue(month.toString(), value);
                }
            }
        }
        noClose.forEach((symbol, date) -> notes.add(noCloseNote(symbol, date)));
        List<String> allNotes = new ArrayList<>(notes);
        allNotes.addAll(undefined);
        AnalyticsStatus status = heldEver.isEmpty() ? AnalyticsStatus.EMPTY
                : available == 0 ? AnalyticsStatus.UNAVAILABLE
                : available == span ? AnalyticsStatus.AVAILABLE : AnalyticsStatus.PARTIAL;
        return new MonthlyReturnsResult(status, asOf(heldEver, series, base, now), base, allNotes, items,
                positive, best, worst);
    }

    DailyReturnSeries dailyReturns(String base, List<PortfolioTransaction> transactions,
                                   Map<String, PriceSeries> series, LocalDate from, Instant now) {
        Objects.requireNonNull(from, "from must not be null");
        List<PortfolioTransaction> active = active(transactions);
        Set<String> heldEver = heldSymbols(active);
        // The comparison answer takes the newest of these across entities, so an entity without a priced
        // observation must not stand in for one with the request time: its asOf stays null.
        Instant asOf = observedAsOf(heldEver, series, base);
        if (heldEver.isEmpty()) {
            return new DailyReturnSeries(false, null, new TreeMap<>(), asOf, List.of());
        }
        LocalDate firstHeld = active.stream()
                .filter(t -> t.action() == PortfolioTransactionAction.BUY && t.symbol() != null)
                .map(PortfolioTransaction::tradeDate).min(Comparator.naturalOrder()).orElseThrow();
        // Without any close the valuation dates are the trade dates alone, and every held one is unpriced.
        LocalDate last = lastDate(heldEver, series);
        TreeSet<LocalDate> dates = allDates(active, heldEver, series, last == null ? LocalDate.MAX : last);
        Map<LocalDate, List<PortfolioHolding>> byDate = ledger.calculateHoldingsByDate(active, List.copyOf(dates));
        Map<LocalDate, BigDecimal[]> flows = flows(active);
        TreeMap<LocalDate, BigDecimal> returns = new TreeMap<>();
        Set<String> notes = new TreeSet<>();
        Map<String, LocalDate> noClose = new HashMap<>();
        BigDecimal previousValue = BigDecimal.ZERO;
        boolean heldPrevious = false;
        for (LocalDate date : dates) {
            List<PortfolioHolding> holdings = byDate.get(date);
            boolean heldNow = !holdings.isEmpty();
            BigDecimal value = value(holdings, date, series, base);
            if ((heldNow || heldPrevious) && date.isAfter(from)) {
                collectUnpriced(holdings, date, series, base, notes, noClose);
                BigDecimal[] flow = flows.getOrDefault(date, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                returns.put(date, dailyReturn(previousValue, value, flow[0], flow[1]));
            }
            previousValue = value;
            heldPrevious = heldNow;
        }
        noClose.forEach((symbol, date) -> notes.add(noCloseNote(symbol, date)));
        return new DailyReturnSeries(true, firstHeld, returns, asOf, List.copyOf(notes));
    }

    CompositionResult compositionHistory(String base, List<PortfolioTransaction> transactions,
                                         Map<String, PriceSeries> series, int months, int top, Instant now) {
        List<PortfolioTransaction> active = active(transactions);
        if (active.isEmpty()) {
            return new CompositionResult(AnalyticsStatus.EMPTY, now, base, List.of(), List.of(), List.of());
        }
        Set<String> heldEver = heldSymbols(active);
        if (heldEver.isEmpty()) {
            return new CompositionResult(AnalyticsStatus.EMPTY, now, base, List.of(), List.of(), List.of());
        }
        LocalDate last = lastDate(heldEver, series);
        if (last == null) {
            List<String> notes = heldEver.stream().map(s -> unpricedNote(s, series.get(s), base)).toList();
            return new CompositionResult(AnalyticsStatus.UNAVAILABLE, now, base, notes, List.of(), List.of());
        }
        LocalDate windowStart = last.minusMonths(Math.max(months, 1));
        Map<String, LocalDate> weekLast = new HashMap<>();
        for (LocalDate date : closeDates(heldEver, series, last)) {
            if (date.isAfter(windowStart)) {
                String week = date.get(IsoFields.WEEK_BASED_YEAR) + "-" + date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
                weekLast.merge(week, date, (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        List<LocalDate> samples = weekLast.values().stream().sorted().toList();
        Map<LocalDate, List<PortfolioHolding>> byDate = ledger.calculateHoldingsByDate(active, samples);

        Set<String> heldInWindow = new TreeSet<>();
        Set<String> notes = new TreeSet<>();
        Map<String, LocalDate> noClose = new HashMap<>();
        for (LocalDate date : samples) {
            byDate.get(date).forEach(holding -> heldInWindow.add(holding.symbol()));
            collectUnpriced(byDate.get(date), date, series, base, notes, noClose);
        }
        noClose.forEach((symbol, date) -> notes.add(noCloseNote(symbol, date)));
        Instant asOf = asOf(heldEver, series, base, now);
        if (heldInWindow.isEmpty()) {
            return new CompositionResult(AnalyticsStatus.EMPTY, asOf, base, List.of(), samples, List.of());
        }

        LocalDate latest = samples.get(samples.size() - 1);
        List<String> ranked = byDate.get(latest).stream()
                .sorted(Comparator.comparing((PortfolioHolding h) -> holdingValue(h, latest, series, base),
                                Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
                        .thenComparing(PortfolioHolding::symbol))
                .map(PortfolioHolding::symbol).toList();
        List<String> own = ranked.subList(0, Math.min(Math.max(top, 0), ranked.size()));
        Set<String> others = new TreeSet<>(heldInWindow);
        own.forEach(others::remove);

        List<CompositionResult.Series> result = new ArrayList<>();
        for (String symbol : own) {
            List<BigDecimal> values = new ArrayList<>();
            samples.forEach(date -> values.add(symbolValue(symbol, date, byDate.get(date), series, base)));
            result.add(new CompositionResult.Series(symbol, values));
        }
        if (!others.isEmpty()) {
            List<BigDecimal> values = new ArrayList<>();
            for (LocalDate date : samples) {
                BigDecimal sum = BigDecimal.ZERO;
                for (String symbol : others) {
                    BigDecimal value = rawSymbolValue(symbol, date, byDate.get(date), series, base);
                    if (value == null) {
                        sum = null;
                        break;
                    }
                    sum = sum.add(value);
                }
                values.add(sum == null ? null : sum.setScale(4, RoundingMode.HALF_UP));
            }
            result.add(new CompositionResult.Series(OTHERS_KEY, values));
        }
        boolean anyNull = result.stream().flatMap(s -> s.values().stream()).anyMatch(v -> v == null);
        boolean anyValue = result.stream().flatMap(s -> s.values().stream()).anyMatch(v -> v != null);
        AnalyticsStatus status = !anyNull ? AnalyticsStatus.AVAILABLE
                : anyValue ? AnalyticsStatus.PARTIAL : AnalyticsStatus.UNAVAILABLE;
        return new CompositionResult(status, asOf, base, List.copyOf(notes), samples, result);
    }

    // ---------------------------------------------------------------- helpers

    private static BigDecimal dailyReturn(BigDecimal previousValue, BigDecimal value, BigDecimal inflow,
                                          BigDecimal outflow) {
        if (previousValue == null || value == null) {
            return null;
        }
        BigDecimal denominator = previousValue.add(inflow);
        if (denominator.signum() <= 0) {
            return null;
        }
        return value.add(outflow).subtract(previousValue).subtract(inflow).divide(denominator, MC);
    }

    private static List<PortfolioTransaction> active(List<PortfolioTransaction> transactions) {
        return transactions.stream().filter(t -> t.voidedAt() == null).toList();
    }

    private static Set<String> heldSymbols(List<PortfolioTransaction> active) {
        Set<String> symbols = new TreeSet<>();
        for (PortfolioTransaction t : active) {
            if (t.action() == PortfolioTransactionAction.BUY && t.symbol() != null) {
                symbols.add(t.symbol());
            }
        }
        return symbols;
    }

    private static LocalDate lastDate(Set<String> heldEver, Map<String, PriceSeries> series) {
        LocalDate last = null;
        for (String symbol : heldEver) {
            PriceSeries s = series.get(symbol);
            if (s != null && !s.isEmpty() && (last == null || s.lastDate().isAfter(last))) {
                last = s.lastDate();
            }
        }
        return last;
    }

    private static TreeSet<LocalDate> closeDates(Set<String> heldEver, Map<String, PriceSeries> series,
                                                 LocalDate last) {
        TreeSet<LocalDate> dates = new TreeSet<>();
        for (String symbol : heldEver) {
            PriceSeries s = series.get(symbol);
            if (s != null) {
                dates.addAll(s.closes().headMap(last, true).keySet());
            }
        }
        return dates;
    }

    /** Close dates of held symbols plus trade dates, so flows on non-trading days are still applied. */
    private static TreeSet<LocalDate> allDates(List<PortfolioTransaction> active, Set<String> heldEver,
                                               Map<String, PriceSeries> series, LocalDate last) {
        TreeSet<LocalDate> dates = closeDates(heldEver, series, last);
        for (PortfolioTransaction t : active) {
            if (!t.tradeDate().isAfter(last)) {
                dates.add(t.tradeDate());
            }
        }
        return dates;
    }

    /** Per date: [inflow, outflow] in base currency (inflows at start of day, outflows at end). */
    private static Map<LocalDate, BigDecimal[]> flows(List<PortfolioTransaction> active) {
        Map<LocalDate, BigDecimal[]> flows = new HashMap<>();
        for (PortfolioTransaction t : active) {
            BigDecimal inflow = BigDecimal.ZERO;
            BigDecimal outflow = BigDecimal.ZERO;
            switch (t.action()) {
                case BUY -> inflow = t.quantity().multiply(t.price()).add(t.fee()).multiply(t.fxRateToBase());
                case FEE -> inflow = t.fee().multiply(t.fxRateToBase());
                case SELL -> outflow = t.quantity().multiply(t.price()).subtract(t.fee()).multiply(t.fxRateToBase());
                case DIVIDEND -> outflow = t.price().multiply(t.fxRateToBase());
                default -> { }
            }
            BigDecimal[] pair = flows.computeIfAbsent(t.tradeDate(),
                    d -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            pair[0] = pair[0].add(inflow);
            pair[1] = pair[1].add(outflow);
        }
        return flows;
    }

    private static boolean priced(PriceSeries s, String base) {
        return s != null && !s.isEmpty() && base.equalsIgnoreCase(s.currency());
    }

    private static BigDecimal holdingValue(PortfolioHolding holding, LocalDate date, Map<String, PriceSeries> series,
                                           String base) {
        PriceSeries s = series.get(holding.symbol());
        if (!priced(s, base)) {
            return null;
        }
        BigDecimal close = s.floorClose(date);
        return close == null ? null : holding.quantity().multiply(close);
    }

    /** Sum of held values at {@code date}; zero when nothing is held, null when any held symbol is unpriced. */
    private static BigDecimal value(List<PortfolioHolding> holdings, LocalDate date, Map<String, PriceSeries> series,
                                    String base) {
        BigDecimal total = BigDecimal.ZERO;
        for (PortfolioHolding holding : holdings) {
            BigDecimal value = holdingValue(holding, date, series, base);
            if (value == null) {
                return null;
            }
            total = total.add(value);
        }
        return total;
    }

    private static BigDecimal symbolValue(String symbol, LocalDate date, List<PortfolioHolding> holdings,
                                          Map<String, PriceSeries> series, String base) {
        BigDecimal value = rawSymbolValue(symbol, date, holdings, series, base);
        return value == null ? null : value.setScale(4, RoundingMode.HALF_UP);
    }

    /** Unrounded value of the symbol at the date: zero when not held, null when held but unpriced. */
    private static BigDecimal rawSymbolValue(String symbol, LocalDate date, List<PortfolioHolding> holdings,
                                             Map<String, PriceSeries> series, String base) {
        for (PortfolioHolding holding : holdings) {
            if (holding.symbol().equals(symbol)) {
                return holdingValue(holding, date, series, base);
            }
        }
        return BigDecimal.ZERO;
    }

    private static void collectUnpriced(List<PortfolioHolding> holdings, LocalDate date,
                                        Map<String, PriceSeries> series, String base, Set<String> notes,
                                        Map<String, LocalDate> noClose) {
        for (PortfolioHolding holding : holdings) {
            PriceSeries s = series.get(holding.symbol());
            if (!priced(s, base)) {
                notes.add(unpricedNote(holding.symbol(), s, base));
            } else if (s.floorClose(date) == null) {
                noClose.putIfAbsent(holding.symbol(), date);
            }
        }
    }

    private static String noCloseNote(String symbol, LocalDate date) {
        return symbol + ": no close on or before " + date;
    }

    private static String unpricedNote(String symbol, PriceSeries s, String base) {
        if (s == null || s.isEmpty()) {
            return symbol + ": no price history";
        }
        return symbol + ": currency " + s.currency() + " differs from base " + base + "; no FX conversion";
    }

    /** The newest last observation of the held symbols priced in the base currency, else the request time. */
    private static Instant asOf(Set<String> heldEver, Map<String, PriceSeries> series, String base, Instant now) {
        Instant observed = observedAsOf(heldEver, series, base);
        return observed != null ? observed : now;
    }

    /** The newest last observation of the held symbols priced in the base currency; null when there is none. */
    private static Instant observedAsOf(Set<String> heldEver, Map<String, PriceSeries> series, String base) {
        Instant newest = null;
        for (String symbol : heldEver) {
            PriceSeries s = series.get(symbol);
            if (priced(s, base) && s.lastObservedAt() != null
                    && (newest == null || s.lastObservedAt().isAfter(newest))) {
                newest = s.lastObservedAt();
            }
        }
        return newest;
    }
}

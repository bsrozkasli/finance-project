package com.ozkaslibasar.financeproject.domain.service;

import com.ozkaslibasar.financeproject.domain.model.PortfolioHolding;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationBy;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationSlice;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.AssetInfo;
import com.ozkaslibasar.financeproject.domain.model.analytics.CompositionResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.DailyReturnSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.GainItem;
import com.ozkaslibasar.financeproject.domain.model.analytics.GainsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingAnalysis;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsAnalysisResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsSort;
import com.ozkaslibasar.financeproject.domain.model.analytics.MonthlyReturnsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.ValuedHolding;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Pure portfolio analytics math over prepared inputs; fractions are ratios (scale 6), money has scale 4. */
public class PortfolioAnalyticsCalculator {

    public static final String CASH_NOTE = "cash is not modelled by the ledger";
    static final String UNCLASSIFIED_KEY = "UNCLASSIFIED";
    static final String UNCLASSIFIED_LABEL = "Sınıflandırılmamış";
    private static final BigDecimal SECTOR_LIMIT = new BigDecimal("0.45");
    private static final BigDecimal HOLDING_LIMIT = new BigDecimal("0.25");
    private static final int WEIGHT_PRECISION = 12;
    private static final int STALE_AFTER_DAYS = 5;
    private static final String NOTHING_HELD_NOTE = "weightDelta1M unavailable: nothing held on ";

    private final PortfolioLedgerService ledger;
    private final PortfolioReturnSeries returnSeries;

    public PortfolioAnalyticsCalculator(PortfolioLedgerService ledger) {
        this.ledger = Objects.requireNonNull(ledger, "ledger must not be null");
        this.returnSeries = new PortfolioReturnSeries(ledger);
    }

    /** Time-weighted monthly returns for the {@code months} calendar months ending with the last close month. */
    public MonthlyReturnsResult monthlyReturns(String baseCurrency, List<PortfolioTransaction> transactions,
                                               Map<String, PriceSeries> series, int months, Instant now) {
        return returnSeries.monthlyReturns(baseCurrency, transactions, series, months, now);
    }

    /**
     * Daily time-weighted returns on the valuation dates after {@code from}, computed as {@code monthlyReturns} does.
     * The series {@code asOf} is the newest observation of a base-currency priced symbol, or null; unlike the monthly
     * result it never falls back to {@code now}, which is therefore not used.
     */
    public DailyReturnSeries dailyReturns(String baseCurrency, List<PortfolioTransaction> transactions,
                                          Map<String, PriceSeries> series, LocalDate from, Instant now) {
        return returnSeries.dailyReturns(baseCurrency, transactions, series, from, now);
    }

    /** Weekly-sampled position values: top-N symbols plus an OTHERS bucket. */
    public CompositionResult compositionHistory(String baseCurrency, List<PortfolioTransaction> transactions,
                                                Map<String, PriceSeries> series, int months, int top, Instant now) {
        return returnSeries.compositionHistory(baseCurrency, transactions, series, months, top, now);
    }

    public PortfolioSnapshot snapshot(String baseCurrency, List<PortfolioHolding> holdings,
                                      Map<String, PriceSeries> series, Instant now) {
        List<String> notes = new ArrayList<>();
        List<ValuedHolding> valued = new ArrayList<>();
        Instant newestObservation = null;
        for (PortfolioHolding holding : holdings) {
            if (holding.quantity() == null || holding.quantity().signum() <= 0) {
                continue;
            }
            PriceSeries priceSeries = series.get(holding.symbol());
            if (priceSeries == null || priceSeries.isEmpty()) {
                notes.add(holding.symbol() + ": no price history");
                valued.add(unpriced(holding, priceSeries));
            } else if (!baseCurrency.equalsIgnoreCase(holding.currency())) {
                notes.add(holding.symbol() + ": currency " + holding.currency() + " differs from base "
                        + baseCurrency + "; no FX conversion");
                valued.add(unpriced(holding, priceSeries));
            } else {
                valued.add(priced(holding, priceSeries));
                Instant observed = priceSeries.lastObservedAt();
                if (observed != null && (newestObservation == null || observed.isAfter(newestObservation))) {
                    newestObservation = observed;
                }
            }
        }
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        valued.stream().filter(ValuedHolding::priced)
                .filter(h -> h.priceDate() != null && h.priceDate().isBefore(today.minusDays(STALE_AFTER_DAYS)))
                .forEach(h -> notes.add(h.symbol() + ": last close " + h.priceDate()));
        notes.add(CASH_NOTE);

        long pricedCount = valued.stream().filter(ValuedHolding::priced).count();
        AnalyticsStatus status = valued.isEmpty() ? AnalyticsStatus.EMPTY
                : pricedCount == valued.size() ? AnalyticsStatus.AVAILABLE
                : pricedCount > 0 ? AnalyticsStatus.PARTIAL : AnalyticsStatus.UNAVAILABLE;
        Instant asOf = newestObservation != null ? newestObservation : now;

        if (status != AnalyticsStatus.AVAILABLE) {
            return new PortfolioSnapshot(status, asOf, baseCurrency, notes, valued, null, null, null, null, null);
        }
        BigDecimal value = sum(valued, ValuedHolding::value);
        BigDecimal cost = sum(valued, ValuedHolding::costBasis);
        BigDecimal pnl = value.subtract(cost);
        BigDecimal dayChange = valued.stream().allMatch(h -> h.dayChange() != null)
                ? sum(valued, ValuedHolding::dayChange) : null;
        if (dayChange == null) {
            valued.stream().filter(h -> h.dayChange() == null).map(ValuedHolding::symbol).sorted().findFirst()
                    .ifPresent(symbol -> notes.add("dayChange unavailable: " + symbol + " has no previous close"));
        }
        BigDecimal dayChangePct = dayChange == null ? null : ratio(dayChange, value.subtract(dayChange));
        return new PortfolioSnapshot(status, asOf, baseCurrency, notes, valued, money(value),
                dayChange == null ? null : money(dayChange), dayChangePct, money(pnl), ratio(pnl, cost));
    }

    public AllocationResult allocation(PortfolioSnapshot snapshot, AllocationBy by, Map<String, AssetInfo> info) {
        Map<String, List<ValuedHolding>> groups = new LinkedHashMap<>();
        Map<String, String> labels = new HashMap<>();
        for (ValuedHolding holding : snapshot.holdings()) {
            String key = holding.symbol();
            String label = holding.symbol();
            if (by == AllocationBy.SECTOR) {
                AssetInfo assetInfo = info.get(holding.symbol());
                String sector = assetInfo == null ? null : assetInfo.sector();
                boolean classified = sector != null && !sector.isBlank();
                key = classified ? sector.trim() : UNCLASSIFIED_KEY;
                label = classified ? sector.trim() : UNCLASSIFIED_LABEL;
            }
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(holding);
            labels.put(key, label);
        }
        List<AllocationSlice> slices = new ArrayList<>();
        groups.forEach((key, members) -> {
            BigDecimal value = members.stream().allMatch(ValuedHolding::priced)
                    ? money(sum(members, ValuedHolding::value)) : null;
            slices.add(new AllocationSlice(key, labels.get(key), value, weight(value, snapshot.value())));
        });
        slices.sort(Comparator.comparing(AllocationSlice::value, Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
                .thenComparing(AllocationSlice::key));
        return new AllocationResult(snapshot.status(), snapshot.asOf(), snapshot.currency(), snapshot.notes(), snapshot.value(),
                by == AllocationBy.SECTOR ? SECTOR_LIMIT : HOLDING_LIMIT, slices);
    }

    public GainsResult gains(PortfolioSnapshot snapshot) {
        int winners = 0;
        int losers = 0;
        for (ValuedHolding holding : snapshot.holdings()) {
            if (holding.pnl() == null) {
                continue;
            }
            if (holding.pnl().signum() > 0) {
                winners++;
            } else if (holding.pnl().signum() < 0) {
                losers++;
            }
        }
        List<GainItem> items = snapshot.holdings().stream()
                .map(h -> new GainItem(h.symbol(), h.pnl(), h.pnlPct()))
                .sorted(Comparator.comparing(GainItem::pnl, Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
                        .thenComparing(GainItem::symbol))
                .toList();
        return new GainsResult(snapshot.status(), snapshot.asOf(), snapshot.currency(), withoutCashNote(snapshot),
                winners, losers, snapshot.unrealizedPnl(), items);
    }

    public HoldingsAnalysisResult holdingsAnalysis(PortfolioSnapshot snapshot,
                                                   List<PortfolioHolding> holdingsOneMonthAgo,
                                                   Map<String, PriceSeries> seriesOneMonthAgo,
                                                   Map<String, AssetInfo> info, HoldingsSort sort) {
        List<String> notes = new ArrayList<>(snapshot.notes());
        List<String> unpricedThen = new ArrayList<>();
        Map<String, BigDecimal> weightThen =
                weightsOneMonthAgo(snapshot, holdingsOneMonthAgo, seriesOneMonthAgo, unpricedThen, notes);
        if (!unpricedThen.isEmpty()) {
            notes.add("weightDelta1M unavailable: " + unpricedThen.stream().sorted().findFirst().orElseThrow()
                    + " not priced one month ago");
        }
        List<HoldingAnalysis> items = new ArrayList<>();
        for (ValuedHolding holding : snapshot.holdings()) {
            AssetInfo assetInfo = info.get(holding.symbol());
            items.add(new HoldingAnalysis(holding.symbol(),
                    assetInfo == null ? null : assetInfo.name(), assetInfo == null ? null : assetInfo.sector(),
                    holding.quantity(), holding.avgCost(), holding.price(), holding.value(), weight(holding.value(), snapshot.value()),
                    holding.dayChange(),
                    windowReturn(holding, holding.previousClose()),
                    windowReturn(holding, floorBefore(holding, false)),
                    windowReturn(holding, floorBefore(holding, true)),
                    holding.pnl(), holding.pnlPct(), weightDelta(holding, snapshot, weightThen)));
        }
        Function<HoldingAnalysis, BigDecimal> key = switch (sort) {
            case WEIGHT -> HoldingAnalysis::weight;
            case DAY_CHANGE -> HoldingAnalysis::return1D;
            case PNL -> HoldingAnalysis::pnl;
        };
        items.sort(Comparator.comparing(key, Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
                .thenComparing(HoldingAnalysis::value, Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
                .thenComparing(HoldingAnalysis::symbol));
        return new HoldingsAnalysisResult(snapshot.status(), snapshot.asOf(), snapshot.currency(), notes, items);
    }

    /** The reference date for one-month-ago weights: the portfolio priceDate minus one month. */
    public LocalDate oneMonthAgo(PortfolioSnapshot snapshot) {
        LocalDate priceDate = snapshot.priceDate();
        return priceDate == null ? null : priceDate.minusMonths(1);
    }

    /** Realized P&L of the current year: all-time realized minus realized before 1 January (ledger average cost). */
    public BigDecimal realizedPnlYtd(List<PortfolioTransaction> transactions, LocalDate today) {
        List<PortfolioTransaction> active = transactions.stream().filter(t -> t.voidedAt() == null).toList();
        LocalDate yearStart = LocalDate.of(today.getYear(), 1, 1);
        List<PortfolioTransaction> beforeYear = active.stream().filter(t -> t.tradeDate().isBefore(yearStart)).toList();
        return money(realizedTotal(active).subtract(realizedTotal(beforeYear)));
    }

    private BigDecimal realizedTotal(List<PortfolioTransaction> transactions) {
        return ledger.calculatePositions(transactions).stream()
                .map(PortfolioHolding::realizedPnl)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal avgCost(PortfolioHolding h) {
        return h.averageCost() == null ? null : money(h.averageCost());
    }

    private static ValuedHolding unpriced(PortfolioHolding h, PriceSeries series) {
        return new ValuedHolding(h.symbol(), h.assetType(), h.quantity(), avgCost(h), h.costBasis(), h.currency(),
                series, null, null, null, null, null, null, null);
    }

    private static ValuedHolding priced(PortfolioHolding h, PriceSeries series) {
        BigDecimal price = series.lastClose();
        BigDecimal previous = series.previousClose();
        BigDecimal value = h.quantity().multiply(price);
        BigDecimal pnl = value.subtract(h.costBasis());
        BigDecimal dayChange = previous == null ? null : h.quantity().multiply(price.subtract(previous));
        return new ValuedHolding(h.symbol(), h.assetType(), h.quantity(), avgCost(h), h.costBasis(), h.currency(),
                series, price, previous, series.lastDate(), money(value), dayChange == null ? null : money(dayChange),
                money(pnl), ratio(pnl, h.costBasis()));
    }

    /**
     * Weight of each symbol one month before the portfolio priceDate; null when that date cannot be valued, in which
     * case the symbols without a usable price then are added to {@code unpricedThen}.
     */
    private Map<String, BigDecimal> weightsOneMonthAgo(PortfolioSnapshot snapshot, List<PortfolioHolding> thenHoldings,
                                                       Map<String, PriceSeries> seriesOneMonthAgo,
                                                       List<String> unpricedThen, List<String> notes) {
        LocalDate then = oneMonthAgo(snapshot);
        if (then == null || snapshot.value() == null) {
            return null;
        }
        if (thenHoldings.isEmpty()) {
            notes.add(NOTHING_HELD_NOTE + then);
            return null;
        }
        Map<String, PriceSeries> seriesBySymbol = new HashMap<>(seriesOneMonthAgo);
        snapshot.holdings().forEach(h -> {
            if (h.series() != null) {
                seriesBySymbol.put(h.symbol(), h.series());
            }
        });
        Map<String, BigDecimal> valueThen = new HashMap<>();
        BigDecimal totalThen = BigDecimal.ZERO;
        for (PortfolioHolding held : thenHoldings) {
            PriceSeries series = seriesBySymbol.get(held.symbol());
            BigDecimal close = series == null ? null : series.floorClose(then);
            if (close == null || !snapshot.currency().equalsIgnoreCase(held.currency())) {
                unpricedThen.add(held.symbol());
                continue;
            }
            BigDecimal value = held.quantity().multiply(close);
            valueThen.put(held.symbol(), value);
            totalThen = totalThen.add(value);
        }
        if (!unpricedThen.isEmpty()) {
            return null;
        }
        if (totalThen.signum() <= 0) {
            notes.add(NOTHING_HELD_NOTE + then);
            return null;
        }
        Map<String, BigDecimal> weights = new HashMap<>();
        for (Map.Entry<String, BigDecimal> entry : valueThen.entrySet()) {
            weights.put(entry.getKey(), entry.getValue().divide(totalThen, WEIGHT_PRECISION, RoundingMode.HALF_UP));
        }
        return weights;
    }

    private static BigDecimal weightDelta(ValuedHolding holding, PortfolioSnapshot snapshot,
                                          Map<String, BigDecimal> weightThen) {
        if (weightThen == null || snapshot.value() == null || holding.value() == null) {
            return null;
        }
        BigDecimal now = holding.value().divide(snapshot.value(), WEIGHT_PRECISION, RoundingMode.HALF_UP);
        BigDecimal then = weightThen.getOrDefault(holding.symbol(), BigDecimal.ZERO);
        return now.subtract(then).multiply(BigDecimal.valueOf(100)).setScale(4, RoundingMode.HALF_UP);
    }

    /** Floor close at priceDate minus one month (months) or seven days; null for unpriced holdings. */
    private static BigDecimal floorBefore(ValuedHolding holding, boolean month) {
        if (holding.series() == null || holding.priceDate() == null) {
            return null;
        }
        LocalDate reference = month ? holding.priceDate().minusMonths(1) : holding.priceDate().minusDays(7);
        return holding.series().floorClose(reference);
    }

    private static BigDecimal windowReturn(ValuedHolding holding, BigDecimal reference) {
        if (holding.price() == null || reference == null || reference.signum() == 0) {
            return null;
        }
        return ratio(holding.price().subtract(reference), reference);
    }

    private static BigDecimal weight(BigDecimal value, BigDecimal total) {
        return value == null || total == null ? null : ratio(value, total);
    }

    private static List<String> withoutCashNote(PortfolioSnapshot snapshot) {
        return snapshot.notes().stream().filter(note -> !CASH_NOTE.equals(note)).toList();
    }

    private static BigDecimal sum(List<ValuedHolding> holdings, Function<ValuedHolding, BigDecimal> field) {
        return holdings.stream().map(field).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal ratio(BigDecimal numerator, BigDecimal denominator) {
        return denominator.signum() == 0 ? null : numerator.divide(denominator, 6, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(4, RoundingMode.HALF_UP);
    }
}

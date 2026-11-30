package com.ozkaslibasar.financeproject.domain.service;

import com.ozkaslibasar.financeproject.domain.model.EarningsEvent;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationBy;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationSlice;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.AssetInfo;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.ValuedHolding;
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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure risk, stop-level, target-weight and rebalance rules over prepared inputs (a portfolio snapshot, stored
 * levels, sector info, earnings dates). It has no ports and no clock: dates and instants are parameters. Fractions
 * are ratios at scale 6, money has scale 4 and percentage points have scale 4. Missing evidence is a null value or a
 * skipped rule, never an estimate.
 */
public class PortfolioRiskCalculator {

    public static final String POLICY_VERSION = "s2-default-2026-11-30";
    public static final String CASH_KEY = "CASH";
    /** A stop distance below this (and above zero) is {@code AT_RISK}. */
    public static final BigDecimal AT_RISK_THRESHOLD = new BigDecimal("0.03");
    /** A stop distance below this and at least {@link #AT_RISK_THRESHOLD} is {@code NEAR}; otherwise {@code SAFE}. */
    public static final BigDecimal NEAR_THRESHOLD = new BigDecimal("0.07");
    public static final BigDecimal HOLDING_LIMIT = new BigDecimal("0.25");
    public static final BigDecimal SECTOR_LIMIT = new BigDecimal("0.45");
    public static final BigDecimal DEEP_LOSS_LIMIT = new BigDecimal("-0.20");
    public static final int EARNINGS_WINDOW_DAYS = 7;
    public static final int MAX_KEY_LENGTH = 32;
    public static final BigDecimal TARGET_SUM_TOLERANCE = new BigDecimal("0.0001");
    public static final BigDecimal MAX_THRESHOLD_PP = new BigDecimal("100");

    public static final String RISK_SCORE_NOTE = "risk score awaits owner confirmation (UI2-Q6)";
    /** The note of the overview {@code riskLevel} filter, which still answers UNAVAILABLE. */
    public static final String RISK_LEVEL_FILTER_NOTE =
            "risk levels await owner confirmation of the risk score (UI2-Q6)";
    public static final String MIXED_CURRENCY_NOTE = "portfolios use different base currencies";
    public static final String DEFAULT_POLICY_NOTE = "default policy: equal weight with a 5% cash target";
    public static final String REBALANCE_CASH_NOTE =
            "cash is not modelled by the ledger; holding gaps are measured within the invested part";
    public static final String NOTHING_HELD_NOTE = "nothing is held";

    private static final String BETA_REASON = "no benchmark series has an approved source (UI2-Q8)";
    private static final String CASH_REASON = PortfolioAnalyticsCalculator.CASH_NOTE;
    private static final String NO_PRICE = "no price";
    private static final String NO_COST_BASIS = "no cost basis";
    private static final String NO_SECTOR = "no sector";
    private static final String NOT_FULLY_PRICED = "portfolio not fully priced";
    private static final String EARNINGS_UNAVAILABLE = "earnings calendar unavailable";

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal CASH_DEFAULT = new BigDecimal("0.05");
    private static final BigDecimal INVESTED_DEFAULT = new BigDecimal("0.95");

    private static final Comparator<StopLevelItem> ITEM_ORDER = Comparator
            .comparing(StopLevelItem::distance, Comparator.nullsLast(Comparator.<BigDecimal>naturalOrder()))
            .thenComparing(StopLevelItem::symbol)
            .thenComparing(StopLevelItem::type)
            .thenComparingLong(StopLevelItem::portfolioId);
    private static final Comparator<RiskAlert> ALERT_ORDER = Comparator
            .comparing(RiskAlert::severity)
            .thenComparing(RiskAlert::code)
            .thenComparing(RiskAlert::symbol, Comparator.nullsLast(Comparator.<String>naturalOrder()))
            .thenComparing(RiskAlert::observed, Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
            .thenComparing(RiskAlert::message);
    private static final Comparator<SkippedRule> SKIPPED_ORDER = Comparator
            .comparing(SkippedRule::rule)
            .thenComparing(SkippedRule::symbol, Comparator.nullsLast(Comparator.<String>naturalOrder()))
            .thenComparing(SkippedRule::reason);
    private static final Comparator<TargetWeight> TARGET_ORDER = Comparator
            .comparing((TargetWeight t) -> CASH_KEY.equals(t.key()))
            .thenComparing(TargetWeight::key);

    private final PortfolioAnalyticsCalculator analytics;

    /** {@code analytics} supplies the holding and sector weights, so alerts agree with the S1 allocation. */
    public PortfolioRiskCalculator(PortfolioAnalyticsCalculator analytics) {
        this.analytics = Objects.requireNonNull(analytics, "analytics must not be null");
    }

    /** One portfolio's inputs: its identity, its valued open holdings and its stored stop rows. */
    public record PortfolioStops(long portfolioId, String portfolioName, String baseCurrency,
                                 PortfolioSnapshot snapshot, List<StoredStopLevel> levels) {
        public PortfolioStops {
            levels = List.copyOf(levels);
        }
    }

    /** Stop-loss counts of one portfolio: breached ones and ones that could not be evaluated for lack of a price. */
    public record StopLossCounts(int breached, int unevaluable) {
    }

    /** Symbols and target keys are stored trimmed and upper-cased; a null key becomes the empty string. */
    public static String normalizeKey(String key) {
        return key == null ? "" : key.trim().toUpperCase(Locale.ROOT);
    }

    /** The overview note that counts stop losses without a price. */
    public static String criticalRiskNote(int unevaluable) {
        return "criticalRiskCount: " + unevaluable + " stop level(s) could not be evaluated";
    }

    // ------------------------------------------------------------------ stops

    /**
     * Evaluates every stored level of every input against the holding's newest close. The result holds all items,
     * ordered; cut it with {@link StopLevelsResult#withItemLimit(int)} when only the first few are needed, which
     * leaves status and notes describing the whole set.
     */
    public StopLevelsResult stopLevels(List<PortfolioStops> inputs, Instant now) {
        List<StopLevelItem> items = new ArrayList<>();
        Set<String> notes = new LinkedHashSet<>();
        Set<String> currencies = new LinkedHashSet<>();
        Instant newest = null;
        for (PortfolioStops input : inputs) {
            Evaluation evaluation = evaluate(input);
            items.addAll(evaluation.items());
            notes.addAll(evaluation.notes());
            currencies.add(normalizeKey(input.baseCurrency()));
            Instant observed = evaluation.newestObservation();
            if (observed != null && (newest == null || observed.isAfter(newest))) {
                newest = observed;
            }
        }
        items.sort(ITEM_ORDER);
        String currency = currencies.size() == 1 ? currencies.iterator().next() : null;
        if (currencies.size() > 1) {
            notes.add(MIXED_CURRENCY_NOTE);
        }
        return new StopLevelsResult(stopStatus(items), newest != null ? newest : now, currency, List.copyOf(notes),
                AT_RISK_THRESHOLD, NEAR_THRESHOLD, items);
    }

    /** Breached and not-evaluable stop losses of one portfolio, for the overview's critical risk count. */
    public StopLossCounts stopLossCounts(PortfolioStops input) {
        int breached = 0;
        int unevaluable = 0;
        for (StopLevelItem item : evaluate(input).items()) {
            if (item.type() != StopLevelType.STOP_LOSS) {
                continue;
            }
            if (item.status() == StopStatus.BREACHED) {
                breached++;
            } else if (item.status() == StopStatus.NA) {
                unevaluable++;
            }
        }
        return new StopLossCounts(breached, unevaluable);
    }

    /**
     * The item a stop-level write answers with: the {@code STOP_LOSS} item of {@code symbol} when it has one,
     * otherwise its {@code TAKE_PROFIT} item.
     *
     * @throws NoSuchElementException when {@code input} holds no evaluable level for the symbol
     */
    public StopLevelItem primaryStopItem(PortfolioStops input, String symbol) {
        String key = normalizeKey(symbol);
        List<StopLevelItem> forSymbol = evaluate(input).items().stream().filter(i -> i.symbol().equals(key)).toList();
        return forSymbol.stream().filter(i -> i.type() == StopLevelType.STOP_LOSS).findFirst()
                .or(() -> forSymbol.stream().filter(i -> i.type() == StopLevelType.TAKE_PROFIT).findFirst())
                .orElseThrow(() -> new NoSuchElementException("no stop level for " + key));
    }

    /**
     * Validates a stop-level write against the open positions in {@code snapshot} and returns the row to store:
     * symbol trimmed and upper-cased, levels at scale 6. The checks run in the order of their messages.
     *
     * @throws PortfolioRuleViolationException when no level is given, a level is not positive after rounding to
     *                                         scale 6, or the symbol is not an open position
     */
    public StoredStopLevel validateStopLevel(long portfolioId, String symbol, BigDecimal stopLoss,
                                             BigDecimal takeProfit, PortfolioSnapshot snapshot) {
        if (stopLoss == null && takeProfit == null) {
            throw new PortfolioRuleViolationException("at least one level is required");
        }
        BigDecimal loss = storedLevel(stopLoss);
        BigDecimal profit = storedLevel(takeProfit);
        String key = normalizeKey(symbol);
        if (!openHoldings(snapshot).containsKey(key)) {
            throw new PortfolioRuleViolationException("no open position for " + key);
        }
        return new StoredStopLevel(portfolioId, key, loss, profit);
    }

    private static BigDecimal storedLevel(BigDecimal level) {
        if (level == null) {
            return null;
        }
        BigDecimal rounded = level.signum() <= 0 ? level : level.setScale(6, RoundingMode.HALF_UP);
        if (rounded.signum() <= 0) {
            throw new PortfolioRuleViolationException("levels must be positive");
        }
        return rounded;
    }

    private record Evaluation(List<StopLevelItem> items, List<String> notes, Instant newestObservation) {
    }

    private Evaluation evaluate(PortfolioStops input) {
        Map<String, ValuedHolding> open = openHoldings(input.snapshot());
        List<StoredStopLevel> levels = input.levels().stream()
                .sorted(Comparator.comparing(level -> normalizeKey(level.symbol()))).toList();
        List<StopLevelItem> items = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Instant newest = null;
        for (StoredStopLevel level : levels) {
            String symbol = normalizeKey(level.symbol());
            ValuedHolding holding = open.get(symbol);
            if (holding == null) {
                notes.add(symbol + ": position closed; stored levels ignored");
                continue;
            }
            if (holding.currency() != null && !input.baseCurrency().equalsIgnoreCase(holding.currency())) {
                notes.add(symbol + ": levels are in " + holding.currency());
            }
            BigDecimal price = stopPrice(holding);
            if (level.stopLoss() != null) {
                items.add(stopItem(input, symbol, StopLevelType.STOP_LOSS, price, level.stopLoss()));
            }
            if (level.takeProfit() != null) {
                items.add(stopItem(input, symbol, StopLevelType.TAKE_PROFIT, price, level.takeProfit()));
            }
            Instant observed = holding.series() == null ? null : holding.series().lastObservedAt();
            if (price != null && observed != null && (newest == null || observed.isAfter(newest))) {
                newest = observed;
            }
        }
        return new Evaluation(items, notes, newest);
    }

    /**
     * The newest close of the holding's own series. It is an instrument price: S1 leaves {@code ValuedHolding.price}
     * null for a holding in another currency, but a stop compares prices in the instrument's currency and needs no
     * FX. A close that is not positive is no evidence.
     */
    private static BigDecimal stopPrice(ValuedHolding holding) {
        PriceSeries series = holding.series();
        if (series == null || series.isEmpty()) {
            return null;
        }
        BigDecimal close = series.lastClose();
        return close != null && close.signum() > 0 ? close : null;
    }

    private static StopLevelItem stopItem(PortfolioStops input, String symbol, StopLevelType type, BigDecimal price,
                                          BigDecimal level) {
        BigDecimal distance = null;
        if (price != null) {
            BigDecimal room = type == StopLevelType.STOP_LOSS ? price.subtract(level) : level.subtract(price);
            distance = room.divide(price, 6, RoundingMode.HALF_UP);
        }
        return new StopLevelItem(input.portfolioId(), input.portfolioName(), symbol, type, price, level, distance,
                bucket(distance));
    }

    private static StopStatus bucket(BigDecimal distance) {
        if (distance == null) {
            return StopStatus.NA;
        }
        if (distance.signum() <= 0) {
            return StopStatus.BREACHED;
        }
        if (distance.compareTo(AT_RISK_THRESHOLD) < 0) {
            return StopStatus.AT_RISK;
        }
        return distance.compareTo(NEAR_THRESHOLD) < 0 ? StopStatus.NEAR : StopStatus.SAFE;
    }

    private static AnalyticsStatus stopStatus(List<StopLevelItem> items) {
        if (items.isEmpty()) {
            return AnalyticsStatus.EMPTY;
        }
        long priced = items.stream().filter(item -> item.distance() != null).count();
        return priced == items.size() ? AnalyticsStatus.AVAILABLE
                : priced > 0 ? AnalyticsStatus.PARTIAL : AnalyticsStatus.UNAVAILABLE;
    }

    private static Map<String, ValuedHolding> openHoldings(PortfolioSnapshot snapshot) {
        Map<String, ValuedHolding> open = new LinkedHashMap<>();
        for (ValuedHolding holding : snapshot.holdings()) {
            open.putIfAbsent(normalizeKey(holding.symbol()), holding);
        }
        return open;
    }

    // ----------------------------------------------------------------- alerts

    /**
     * Applies the risk policy to one portfolio.
     *
     * @param earningsOrNull the earnings dates of the open symbols, or {@code null} when the calendar fetch failed
     * @param severityOrNull filters {@code items} only; {@code counts} always cover every alert
     * @param today          the current UTC date, which starts the 7-day earnings window
     */
    public RiskAlertsResult riskAlerts(PortfolioStops input, Map<String, AssetInfo> info,
                                       List<EarningsEvent> earningsOrNull, AlertSeverity severityOrNull,
                                       LocalDate today) {
        PortfolioSnapshot snapshot = input.snapshot();
        Map<String, AssetInfo> sectors = info == null ? Map.of() : info;
        List<String> notes = new ArrayList<>(snapshot.notes());
        notes.add(RISK_SCORE_NOTE);
        if (snapshot.holdings().isEmpty()) {
            return new RiskAlertsResult(AnalyticsStatus.EMPTY, snapshot.asOf(), input.baseCurrency(), notes, null, null,
                    POLICY_VERSION, new RiskAlertsResult.Counts(0, 0, 0), List.of(), List.of());
        }
        List<RiskAlert> alerts = new ArrayList<>();
        List<SkippedRule> skipped = new ArrayList<>();
        stopAlerts(input, alerts, skipped);
        concentrationAlerts(snapshot, sectors, alerts, skipped);
        lossAlerts(snapshot, alerts, skipped);
        boolean earningsFailed = earningsOrNull == null;
        if (earningsFailed) {
            skipped.add(new SkippedRule(null, RiskAlertCode.UPCOMING_EARNINGS, EARNINGS_UNAVAILABLE));
        } else {
            earningsAlerts(snapshot, earningsOrNull, today, alerts);
        }
        skipped.add(new SkippedRule(null, RiskAlertCode.HIGH_BETA, BETA_REASON));
        skipped.add(new SkippedRule(null, RiskAlertCode.LOW_CASH, CASH_REASON));
        skipped.add(new SkippedRule(null, RiskAlertCode.IDLE_CASH, CASH_REASON));

        alerts.sort(ALERT_ORDER);
        skipped.sort(SKIPPED_ORDER);
        RiskAlertsResult.Counts counts = new RiskAlertsResult.Counts(count(alerts, AlertSeverity.CRITICAL),
                count(alerts, AlertSeverity.WARNING), count(alerts, AlertSeverity.INFO));
        List<RiskAlert> items = severityOrNull == null ? alerts
                : alerts.stream().filter(a -> a.severity() == severityOrNull).toList();
        AnalyticsStatus status = earningsFailed && snapshot.status() == AnalyticsStatus.AVAILABLE
                ? AnalyticsStatus.PARTIAL : snapshot.status();
        return new RiskAlertsResult(status, snapshot.asOf(), input.baseCurrency(), notes, null, null, POLICY_VERSION,
                counts, items, skipped);
    }

    private void stopAlerts(PortfolioStops input, List<RiskAlert> alerts, List<SkippedRule> skipped) {
        for (StopLevelItem item : evaluate(input).items()) {
            if (item.type() != StopLevelType.STOP_LOSS) {
                continue; // take-profit levels never raise an alert
            }
            String symbol = item.symbol();
            switch (item.status()) {
                case BREACHED -> alerts.add(new RiskAlert(RiskAlertCode.STOP_BREACHED, AlertSeverity.CRITICAL,
                        "Stop seviyesi aşıldı", symbol + " fiyatı zarar durdur seviyesinin altında.", symbol,
                        item.distance(), new BigDecimal("0"), AlertAction.VIEW_STOP));
                case AT_RISK -> alerts.add(new RiskAlert(RiskAlertCode.STOP_AT_RISK, AlertSeverity.WARNING,
                        "Stop seviyesine çok yakın",
                        symbol + " zarar durdur seviyesine " + percent(item.distance()) + " uzaklıkta.", symbol,
                        item.distance(), AT_RISK_THRESHOLD, AlertAction.VIEW_STOP));
                case NA -> skipped.add(new SkippedRule(symbol, RiskAlertCode.STOP_BREACHED, NO_PRICE));
                default -> {
                }
            }
        }
    }

    private void concentrationAlerts(PortfolioSnapshot snapshot, Map<String, AssetInfo> info, List<RiskAlert> alerts,
                                     List<SkippedRule> skipped) {
        if (snapshot.value() == null) {
            skipped.add(new SkippedRule(null, RiskAlertCode.HOLDING_CONCENTRATION, NOT_FULLY_PRICED));
            skipped.add(new SkippedRule(null, RiskAlertCode.SECTOR_CONCENTRATION, NOT_FULLY_PRICED));
            return;
        }
        for (AllocationSlice slice : analytics.allocation(snapshot, AllocationBy.HOLDING, info).slices()) {
            if (slice.weight() != null && slice.weight().compareTo(HOLDING_LIMIT) > 0) {
                alerts.add(new RiskAlert(RiskAlertCode.HOLDING_CONCENTRATION, AlertSeverity.WARNING,
                        "Tek varlık yoğunlaşması",
                        slice.key() + " portföyün " + percent(slice.weight()) + " kadarını oluşturuyor (sınır "
                                + percent(HOLDING_LIMIT) + ").",
                        slice.key(), slice.weight(), HOLDING_LIMIT, AlertAction.REVIEW));
            }
        }
        for (AllocationSlice slice : analytics.allocation(snapshot, AllocationBy.SECTOR, info).slices()) {
            boolean classified = !PortfolioAnalyticsCalculator.UNCLASSIFIED_KEY.equals(slice.key());
            if (classified && slice.weight() != null && slice.weight().compareTo(SECTOR_LIMIT) > 0) {
                alerts.add(new RiskAlert(RiskAlertCode.SECTOR_CONCENTRATION, AlertSeverity.WARNING,
                        "Sektör yoğunlaşması",
                        slice.label() + " sektörü portföyün " + percent(slice.weight()) + " kadarını oluşturuyor (sınır "
                                + percent(SECTOR_LIMIT) + ").",
                        null, slice.weight(), SECTOR_LIMIT, AlertAction.REVIEW));
            }
        }
        for (ValuedHolding holding : snapshot.holdings()) {
            AssetInfo assetInfo = info.get(holding.symbol());
            if (assetInfo == null || assetInfo.sector() == null || assetInfo.sector().isBlank()) {
                skipped.add(new SkippedRule(holding.symbol(), RiskAlertCode.SECTOR_CONCENTRATION, NO_SECTOR));
            }
        }
    }

    private void lossAlerts(PortfolioSnapshot snapshot, List<RiskAlert> alerts, List<SkippedRule> skipped) {
        for (ValuedHolding holding : snapshot.holdings()) {
            if (!holding.priced()) {
                skipped.add(new SkippedRule(holding.symbol(), RiskAlertCode.DEEP_LOSS, NO_PRICE));
            } else if (holding.pnlPct() == null) {
                skipped.add(new SkippedRule(holding.symbol(), RiskAlertCode.DEEP_LOSS, NO_COST_BASIS));
            } else if (holding.pnlPct().compareTo(DEEP_LOSS_LIMIT) < 0) {
                alerts.add(new RiskAlert(RiskAlertCode.DEEP_LOSS, AlertSeverity.WARNING, "Derin zarar",
                        holding.symbol() + " maliyetine göre " + percent(holding.pnlPct()) + " zararda (sınır "
                                + percent(DEEP_LOSS_LIMIT) + ").",
                        holding.symbol(), holding.pnlPct(), DEEP_LOSS_LIMIT, AlertAction.REVIEW));
            }
        }
    }

    private void earningsAlerts(PortfolioSnapshot snapshot, List<EarningsEvent> events, LocalDate today,
                                List<RiskAlert> alerts) {
        Map<String, ValuedHolding> open = openHoldings(snapshot);
        LocalDate last = today.plusDays(EARNINGS_WINDOW_DAYS);
        Map<String, LocalDate> earliest = new TreeMap<>();
        for (EarningsEvent event : events) {
            if (event == null || event.symbol() == null || event.date() == null) {
                continue;
            }
            String symbol = normalizeKey(event.symbol());
            if (!open.containsKey(symbol)) {
                continue;
            }
            LocalDate date;
            try {
                date = LocalDate.parse(event.date().trim());
            } catch (DateTimeParseException e) {
                continue; // an unparsable event date is ignored
            }
            if (!date.isBefore(today) && !date.isAfter(last)) {
                earliest.merge(symbol, date, (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        earliest.forEach((symbol, date) -> {
            String shown = open.get(symbol).symbol();
            alerts.add(new RiskAlert(RiskAlertCode.UPCOMING_EARNINGS, AlertSeverity.INFO, "Yaklaşan bilanço",
                    shown + " " + date + " tarihinde finansal sonuç açıklayacak.", shown, null, null,
                    AlertAction.VIEW_CALENDAR));
        });
    }

    private static int count(List<RiskAlert> alerts, AlertSeverity severity) {
        return (int) alerts.stream().filter(a -> a.severity() == severity).count();
    }

    /** A fraction as a percent with one decimal, a {@code .} separator and a {@code %} prefix, e.g. {@code %-21.4}. */
    private static String percent(BigDecimal fraction) {
        return "%" + fraction.multiply(HUNDRED).setScale(1, RoundingMode.HALF_UP).toPlainString();
    }

    // ---------------------------------------------------------------- targets

    /** Equal weight across the open holdings (sorted by symbol) with 95 % invested and a 5 % cash target. */
    public List<TargetWeight> defaultTargets(PortfolioSnapshot snapshot) {
        Set<String> symbols = new TreeSet<>(openHoldings(snapshot).keySet());
        if (symbols.isEmpty()) {
            return List.of();
        }
        BigDecimal each = INVESTED_DEFAULT.divide(BigDecimal.valueOf(symbols.size()), 6, RoundingMode.HALF_UP);
        List<TargetWeight> targets = new ArrayList<>();
        symbols.forEach(symbol -> targets.add(new TargetWeight(symbol, each)));
        targets.add(new TargetWeight(CASH_KEY, CASH_DEFAULT.setScale(6, RoundingMode.HALF_UP)));
        return targets;
    }

    /** The stored targets (keys ordered, {@code CASH} last), or the default policy when none are stored. */
    public TargetWeightsResult targetWeights(PortfolioSnapshot snapshot, List<TargetWeight> stored, Instant now) {
        if (stored != null && !stored.isEmpty()) {
            return new TargetWeightsResult(AnalyticsStatus.AVAILABLE, now, snapshot.currency(), List.of(), false,
                    stored.stream().sorted(TARGET_ORDER).toList());
        }
        List<TargetWeight> defaults = defaultTargets(snapshot);
        return new TargetWeightsResult(defaults.isEmpty() ? AnalyticsStatus.EMPTY : AnalyticsStatus.AVAILABLE, now,
                snapshot.currency(), List.of(DEFAULT_POLICY_NOTE), true, defaults);
    }

    /**
     * Validates a target-weight write and returns the rows to store: keys trimmed and upper-cased, weights at scale
     * 6, ordered by key with {@code CASH} last. The checks run in the order of their messages, each over the whole
     * list. Keys that are not held are allowed.
     */
    public List<TargetWeight> validateTargets(List<TargetWeight> targets) {
        if (targets == null || targets.isEmpty()) {
            throw new PortfolioRuleViolationException("targets must not be empty");
        }
        List<String> keys = new ArrayList<>();
        for (TargetWeight target : targets) {
            String key = target == null ? "" : normalizeKey(target.key());
            if (key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
                throw new PortfolioRuleViolationException("invalid key");
            }
            keys.add(key);
        }
        Set<String> seen = new HashSet<>();
        for (String key : keys) {
            if (!seen.add(key)) {
                throw new PortfolioRuleViolationException("duplicate key " + key);
            }
        }
        List<TargetWeight> normalized = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < targets.size(); i++) {
            BigDecimal weight = targets.get(i).weight();
            if (weight == null || weight.signum() < 0 || weight.compareTo(BigDecimal.ONE) > 0) {
                throw new PortfolioRuleViolationException("weight out of range for " + keys.get(i));
            }
            BigDecimal rounded = weight.setScale(6, RoundingMode.HALF_UP);
            normalized.add(new TargetWeight(keys.get(i), rounded));
            sum = sum.add(rounded);
        }
        if (sum.subtract(BigDecimal.ONE).abs().compareTo(TARGET_SUM_TOLERANCE) > 0) {
            throw new PortfolioRuleViolationException("weights must sum to 1");
        }
        normalized.sort(TARGET_ORDER);
        return normalized;
    }

    // -------------------------------------------------------------- rebalance

    /** @throws IllegalArgumentException unless {@code 0 < thresholdPp <= 100} */
    public void validateThresholdPp(BigDecimal thresholdPp) {
        if (thresholdPp == null || thresholdPp.signum() <= 0 || thresholdPp.compareTo(MAX_THRESHOLD_PP) > 0) {
            throw new IllegalArgumentException("thresholdPp must be greater than 0 and at most 100");
        }
    }

    /**
     * Compares target weights with the current weights of the open holdings, without any quantity or order.
     * There is no cash model, so current weights are fractions of the holdings value and the non-cash targets are
     * renormalized to sum to 1; the {@code CASH} row only shows its target. {@code storedOrNull} falls back to the
     * default policy when it is null or empty.
     *
     * @throws IllegalArgumentException unless {@code 0 < thresholdPp <= 100}
     */
    public RebalanceResult rebalance(PortfolioSnapshot snapshot, List<TargetWeight> storedOrNull,
                                     BigDecimal thresholdPp) {
        validateThresholdPp(thresholdPp);
        boolean hasStored = storedOrNull != null && !storedOrNull.isEmpty();
        boolean holdingsOpen = !snapshot.holdings().isEmpty();
        if (!holdingsOpen && !hasStored) {
            return new RebalanceResult(AnalyticsStatus.EMPTY, snapshot.asOf(), snapshot.currency(), snapshot.notes(),
                    thresholdPp, List.of());
        }
        List<TargetWeight> targets = hasStored ? storedOrNull : defaultTargets(snapshot);
        Map<String, BigDecimal> investedTargets = new TreeMap<>();
        BigDecimal cashTarget = null;
        for (TargetWeight target : targets) {
            String key = normalizeKey(target.key());
            BigDecimal weight = target.weight().setScale(6, RoundingMode.HALF_UP);
            if (CASH_KEY.equals(key)) {
                cashTarget = cashTarget == null ? weight : cashTarget.add(weight);
            } else {
                investedTargets.merge(key, weight, BigDecimal::add);
            }
        }
        BigDecimal investedSum = investedTargets.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<String, ValuedHolding> held = openHoldings(snapshot);
        Set<String> keys = new TreeSet<>(investedTargets.keySet());
        keys.addAll(held.keySet());
        BigDecimal value = snapshot.value();
        boolean measurable = !holdingsOpen || (value != null && value.signum() > 0);

        List<RebalanceItem> items = new ArrayList<>();
        for (String key : keys) {
            BigDecimal target = investedSum.signum() == 0 ? BigDecimal.ZERO.setScale(6)
                    : investedTargets.getOrDefault(key, BigDecimal.ZERO).divide(investedSum, 6, RoundingMode.HALF_UP);
            if (!measurable) {
                items.add(new RebalanceItem(key, target, null, null, null, null));
                continue;
            }
            ValuedHolding holding = held.get(key);
            BigDecimal current = !holdingsOpen || holding == null
                    ? BigDecimal.ZERO.setScale(6) : holding.value().divide(value, 6, RoundingMode.HALF_UP);
            BigDecimal gap = target.subtract(current);
            BigDecimal gapPp = gap.multiply(HUNDRED).setScale(4, RoundingMode.HALF_UP);
            RebalanceDirection direction = gapPp.abs().compareTo(thresholdPp) <= 0 ? RebalanceDirection.NONE
                    : gapPp.signum() > 0 ? RebalanceDirection.INCREASE : RebalanceDirection.REDUCE;
            BigDecimal notional = !holdingsOpen || direction == RebalanceDirection.NONE ? null
                    : gap.multiply(value).setScale(4, RoundingMode.HALF_UP);
            items.add(new RebalanceItem(key, target, current, gapPp, direction, notional));
        }
        items.sort(Comparator
                .comparing((RebalanceItem item) -> item.gapPp() == null ? null : item.gapPp().abs(),
                        Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
                .thenComparing(RebalanceItem::key));
        if (cashTarget != null) {
            items.add(new RebalanceItem(CASH_KEY, cashTarget, null, null, null, null));
        }

        List<String> notes = new ArrayList<>(snapshot.notes().stream()
                .filter(note -> !PortfolioAnalyticsCalculator.CASH_NOTE.equals(note)).toList());
        notes.add(REBALANCE_CASH_NOTE);
        if (!holdingsOpen) {
            notes.add(NOTHING_HELD_NOTE);
        }
        return new RebalanceResult(holdingsOpen ? snapshot.status() : AnalyticsStatus.AVAILABLE, snapshot.asOf(),
                snapshot.currency(), notes, thresholdPp, items);
    }
}

package com.ozkaslibasar.financeproject.domain.service;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.DailyReturnSeries;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonMetricsResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonPeriod;
import com.ozkaslibasar.financeproject.domain.model.comparison.CorrelationMatrixResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.EntityMetrics;
import com.ozkaslibasar.financeproject.domain.model.comparison.EntitySeries;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnWindow;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnsHeatmapResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskFreeRate;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskReturnResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.Side;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Risk and return comparison of portfolio entities over one shared anchor date: side-by-side metrics, a correlation
 * matrix, risk-return points and a returns heatmap. It is a pure calculation over prepared daily return series: it
 * has no ports and no clock, and it never invents a value (anything without enough evidence is {@code null}).
 *
 * <p>Windows hold the daily returns dated after their start up to and including the anchor. Statistics are
 * computed in {@code double} and rounded once to the wire scale (6 for fractions, 4 for Sharpe and correlation).
 * Volatility annualises with 252 trading days, the Sharpe return with the 365 calendar days of the year over the
 * calendar days from the window start to the anchor.
 */
public class ComparisonCalculator {

    private static final int MIN_SAMPLE = 20;
    private static final double TRADING_DAYS = 252.0;
    private static final double SQRT_TRADING_DAYS = Math.sqrt(TRADING_DAYS);
    private static final double CALENDAR_DAYS_PER_YEAR = 365.0;
    private static final int FRACTION_SCALE = 6;
    private static final int RATIO_SCALE = 4;

    private static final String MIXED_CURRENCY_NOTE =
            "entities use different base currencies; each return is in its own currency";
    private static final String NO_COMMON_CURRENCY_NOTE = "no common currency; Sharpe is null";
    private static final String CORRELATION_NOTE = "correlation needs 20 common daily returns";
    private static final String BETA_NOTE = "beta needs a BIST 100 series, which has no approved source (UI2-Q8)";
    private static final String FEWER_THAN_MINIMUM_NOTE = "fewer than " + MIN_SAMPLE + " daily returns";

    // ------------------------------------------------------------------ public use cases

    /**
     * Side-by-side metrics of two entities over the period window ending on the anchor.
     *
     * @param riskFree annual risk-free rates by upper-case currency code; may be null or lack the currency
     */
    public ComparisonMetricsResult metrics(EntitySeries a, EntitySeries b, ComparisonPeriod period, LocalDate anchor,
                                           Map<String, RiskFreeRate> riskFree, Instant now) {
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(anchor, "anchor");
        List<EntitySeries> entities = List.of(a, b);
        Currency currency = currencyOf(entities);
        RiskFreeRate rate = riskFreeRateFor(riskFree, currency.code());
        Double annualRiskFree = rate == null ? null : rate.annualRate().doubleValue();
        LocalDate start = period.start(anchor);

        Evaluation first = evaluate(a, start, period.code(), anchor, annualRiskFree);
        Evaluation second = evaluate(b, start, period.code(), anchor, annualRiskFree);

        BigDecimal correlation = null;
        boolean correlationNote = false;
        if (first.state() == State.LIVE && second.state() == State.LIVE) {
            Correlation pair = correlate(first.window().defined(), second.window().defined());
            correlation = scaled(pair.value(), RATIO_SCALE);
            correlationNote = pair.common() < MIN_SAMPLE;
        }

        List<String> notes = new ArrayList<>(first.notes());
        notes.addAll(second.notes());
        addCurrencyNotes(notes, currency);
        if (first.state() == State.LIVE || second.state() == State.LIVE) {
            if (currency.code() == null) {
                notes.add(NO_COMMON_CURRENCY_NOTE);
            } else if (rate == null) {
                notes.add("no risk-free rate configured for " + currency.code() + "; Sharpe is null");
            }
        }
        if (correlationNote) {
            notes.add(CORRELATION_NOTE);
        }
        notes.add(BETA_NOTE);

        return new ComparisonMetricsResult(
                combine(List.of(first.status(), second.status())),
                asOf(entities, now),
                currency.code(),
                deduplicate(notes),
                rate == null ? null : rate.annualRate(),
                rate == null ? null : rate.source(),
                correlation,
                first.metrics(),
                second.metrics(),
                better(first.metrics(), second.metrics()));
    }

    /** Pearson correlation of the daily returns of every entity pair over the one-year window. */
    public CorrelationMatrixResult correlation(List<EntitySeries> entities, LocalDate anchor, Instant now) {
        Objects.requireNonNull(anchor, "anchor");
        Currency currency = currencyOf(entities);
        LocalDate start = anchor.minusYears(1);
        int size = entities.size();

        State[] states = new State[size];
        List<NavigableMap<LocalDate, Double>> defined = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            EntitySeries entity = entities.get(i);
            states[i] = stateOf(entity);
            notes.addAll(entity.notes());
            if (states[i] == State.LIVE) {
                defined.add(window(entity.series(), start, anchor).defined());
                if (defined.get(i).size() < MIN_SAMPLE) {
                    notes.add(entity.ref() + ": " + FEWER_THAN_MINIMUM_NOTE);
                }
            } else {
                defined.add(null);
            }
            if (states[i] != State.FORCED) {
                notes.addAll(seriesNotes(entity));
            }
        }
        addCurrencyNotes(notes, currency);

        BigDecimal[][] cells = new BigDecimal[size][size];
        boolean correlationNote = false;
        for (int i = 0; i < size; i++) {
            if (states[i] != State.LIVE) {
                continue;
            }
            if (defined.get(i).size() >= MIN_SAMPLE && !allEqual(toArray(defined.get(i).values()))) {
                // Correlation is undefined at zero variance, so a constant series gets no diagonal either.
                cells[i][i] = BigDecimal.ONE.setScale(RATIO_SCALE);
            }
            for (int j = i + 1; j < size; j++) {
                if (states[j] != State.LIVE) {
                    continue;
                }
                Correlation pair = correlate(defined.get(i), defined.get(j));
                correlationNote |= pair.common() < MIN_SAMPLE;
                cells[i][j] = scaled(pair.value(), RATIO_SCALE);
                cells[j][i] = cells[i][j];
            }
        }
        if (correlationNote) {
            notes.add(CORRELATION_NOTE);
        }

        List<String> labels = new ArrayList<>();
        List<List<BigDecimal>> matrix = new ArrayList<>();
        List<AnalyticsStatus> cellStatuses = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            labels.add(entities.get(i).label());
            matrix.add(Arrays.asList(cells[i]));
            for (int j = 0; j < size; j++) {
                boolean empty = isEmpty(entities.get(i)) || isEmpty(entities.get(j));
                cellStatuses.add(cellStatus(cells[i][j], empty));
            }
        }
        return new CorrelationMatrixResult(combine(cellStatuses), asOf(entities, now), currency.code(),
                deduplicate(notes), labels, matrix);
    }

    /** One volatility and period return point per entity over the period window ending on the anchor. */
    public RiskReturnResult riskReturn(List<EntitySeries> entities, ComparisonPeriod period, LocalDate anchor,
                                       Instant now) {
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(anchor, "anchor");
        Currency currency = currencyOf(entities);
        LocalDate start = period.start(anchor);

        List<RiskReturnResult.Point> points = new ArrayList<>();
        List<AnalyticsStatus> cellStatuses = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (EntitySeries entity : entities) {
            Evaluation evaluation = evaluate(entity, start, period.code(), anchor, null);
            EntityMetrics metrics = evaluation.metrics();
            points.add(new RiskReturnResult.Point(metrics.ref(), metrics.label(), metrics.volatility(),
                    metrics.periodReturn()));
            boolean empty = evaluation.status() == AnalyticsStatus.EMPTY;
            cellStatuses.add(cellStatus(metrics.volatility(), empty));
            cellStatuses.add(cellStatus(metrics.periodReturn(), empty));
            notes.addAll(evaluation.notes());
        }
        addCurrencyNotes(notes, currency);
        return new RiskReturnResult(combine(cellStatuses), asOf(entities, now), currency.code(), deduplicate(notes),
                points);
    }

    /** Period returns of every entity over each requested window ending on the anchor. */
    public ReturnsHeatmapResult heatmap(List<EntitySeries> entities, List<ReturnWindow> windows, LocalDate anchor,
                                        Instant now) {
        Objects.requireNonNull(anchor, "anchor");
        Currency currency = currencyOf(entities);

        List<ReturnsHeatmapResult.Row> rows = new ArrayList<>();
        List<AnalyticsStatus> cellStatuses = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (EntitySeries entity : entities) {
            State state = stateOf(entity);
            notes.addAll(entity.notes());
            List<BigDecimal> values = new ArrayList<>();
            for (ReturnWindow window : windows) {
                BigDecimal value = null;
                if (state == State.LIVE) {
                    Window slice = window(entity.series(), window.start(anchor), anchor);
                    if (!slice.covered()) {
                        notes.add(entity.ref() + ": history shorter than " + window.code());
                    }
                    if (slice.undefined() > 0) {
                        notes.add(entity.ref() + ": " + slice.undefined() + " daily return(s) undefined in the "
                                + window.code() + " window");
                    }
                    value = slice.chainable() ? scaled(compound(slice.values()), FRACTION_SCALE) : null;
                }
                values.add(value);
                cellStatuses.add(cellStatus(value, isEmpty(entity)));
            }
            if (state != State.FORCED) {
                notes.addAll(seriesNotes(entity));
            }
            rows.add(new ReturnsHeatmapResult.Row(entity.ref().toString(), entity.label(), values));
        }
        addCurrencyNotes(notes, currency);
        return new ReturnsHeatmapResult(combine(cellStatuses), asOf(entities, now), currency.code(),
                deduplicate(notes), windows.stream().map(ReturnWindow::code).toList(), rows);
    }

    // ------------------------------------------------------------------ one entity over one window

    private enum State {
        /** Not computed: the caller fixed its status (benchmark, mixed-currency ALL, no portfolios). */
        FORCED,
        /** A computed entity that never held anything. */
        EMPTY,
        LIVE
    }

    private static State stateOf(EntitySeries entity) {
        if (entity.forcedStatus() != null) {
            return State.FORCED;
        }
        return entity.series().heldEver() ? State.LIVE : State.EMPTY;
    }

    private static boolean isEmpty(EntitySeries entity) {
        return entity.forcedStatus() == AnalyticsStatus.EMPTY || stateOf(entity) == State.EMPTY;
    }

    /** The returns of one entity inside a window, and whether its history reaches back to the window start. */
    private record Window(boolean covered, int size, int undefined, NavigableMap<LocalDate, Double> defined) {

        /** The window return is a complete chain: covered, not empty and without undefined days. */
        boolean chainable() {
            return covered && undefined == 0 && size > 0;
        }

        /** The defined returns, oldest first. */
        double[] values() {
            return toArray(defined.values());
        }
    }

    private static Window window(DailyReturnSeries series, LocalDate start, LocalDate anchor) {
        boolean covered = series.firstHeldDate() != null && !series.firstHeldDate().isAfter(start);
        NavigableMap<LocalDate, Double> defined = new TreeMap<>();
        int size = 0;
        int undefined = 0;
        for (Map.Entry<LocalDate, BigDecimal> entry : series.returns().subMap(start, false, anchor, true)
                .entrySet()) {
            size++;
            if (entry.getValue() == null) {
                undefined++;
            } else {
                defined.put(entry.getKey(), entry.getValue().doubleValue());
            }
        }
        return new Window(covered, size, undefined, defined);
    }

    private record Evaluation(State state, Window window, EntityMetrics metrics, AnalyticsStatus status,
                              List<String> notes) {
    }

    private Evaluation evaluate(EntitySeries entity, LocalDate start, String periodCode, LocalDate anchor,
                                Double annualRiskFree) {
        String ref = entity.ref().toString();
        State state = stateOf(entity);
        List<String> notes = new ArrayList<>(entity.notes());
        if (state != State.LIVE) {
            if (state == State.EMPTY) {
                notes.addAll(seriesNotes(entity));
            }
            AnalyticsStatus status = state == State.FORCED ? entity.forcedStatus() : AnalyticsStatus.EMPTY;
            return new Evaluation(state, null,
                    new EntityMetrics(ref, entity.label(), null, null, null, null, null, null, null, null),
                    status, notes);
        }

        Window window = window(entity.series(), start, anchor);
        double[] returns = window.values();
        if (!window.covered()) {
            notes.add(ref + ": history shorter than " + periodCode);
        }
        if (window.undefined() > 0) {
            notes.add(ref + ": " + window.undefined() + " daily return(s) undefined in the window");
        }
        if (returns.length < MIN_SAMPLE) {
            notes.add(ref + ": " + FEWER_THAN_MINIMUM_NOTE);
        }
        notes.addAll(seriesNotes(entity));

        Double periodReturn = null;
        Double maxDrawdown = null;
        if (window.chainable()) {
            periodReturn = compound(returns);
            maxDrawdown = maxDrawdown(returns);
        }
        Double volatility = null;
        Double bestDay = null;
        Double worstDay = null;
        Double positiveDayRatio = null;
        if (returns.length >= MIN_SAMPLE) {
            volatility = sampleStdev(returns) * SQRT_TRADING_DAYS;
            bestDay = Arrays.stream(returns).max().orElseThrow();
            worstDay = Arrays.stream(returns).min().orElseThrow();
            positiveDayRatio = (double) Arrays.stream(returns).filter(r -> r > 0).count() / returns.length;
        }
        Double sharpe = null;
        // Calendar time, not the number of entries: days on which nothing was held have no entry.
        long calendarDays = ChronoUnit.DAYS.between(start, anchor);
        if (periodReturn != null && volatility != null && volatility > 0 && annualRiskFree != null
                && calendarDays > 0) {
            double annualised = Math.pow(1.0 + periodReturn, CALENDAR_DAYS_PER_YEAR / calendarDays) - 1.0;
            sharpe = (annualised - annualRiskFree) / volatility;
        }

        EntityMetrics metrics = new EntityMetrics(ref, entity.label(),
                scaled(periodReturn, FRACTION_SCALE), scaled(volatility, FRACTION_SCALE),
                scaled(sharpe, RATIO_SCALE), scaled(maxDrawdown, FRACTION_SCALE), null,
                scaled(bestDay, FRACTION_SCALE), scaled(worstDay, FRACTION_SCALE),
                scaled(positiveDayRatio, FRACTION_SCALE));
        return new Evaluation(state, window, metrics, entityStatus(metrics, annualRiskFree == null), notes);
    }

    /**
     * AVAILABLE when every field but the permanently missing beta is present (Sharpe is excused without a
     * risk-free rate), UNAVAILABLE when none is, otherwise PARTIAL.
     */
    private static AnalyticsStatus entityStatus(EntityMetrics m, boolean sharpeExcused) {
        BigDecimal[] fields = {m.periodReturn(), m.volatility(), m.sharpe(), m.maxDrawdown(), m.bestDay(),
                m.worstDay(), m.positiveDayRatio()};
        long present = Arrays.stream(fields).filter(Objects::nonNull).count();
        if (present == 0) {
            return AnalyticsStatus.UNAVAILABLE;
        }
        boolean complete = present == fields.length
                || (present == fields.length - 1 && m.sharpe() == null && sharpeExcused);
        return complete ? AnalyticsStatus.AVAILABLE : AnalyticsStatus.PARTIAL;
    }

    private static List<String> seriesNotes(EntitySeries entity) {
        List<String> notes = new ArrayList<>();
        if (entity.series() != null) {
            for (String note : entity.series().notes()) {
                notes.add(entity.ref() + ": " + note);
            }
        }
        return notes;
    }

    // ------------------------------------------------------------------ statistics

    private static double[] toArray(Collection<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static double compound(double[] returns) {
        double wealth = 1.0;
        for (double r : returns) {
            wealth *= 1.0 + r;
        }
        return wealth - 1.0;
    }

    /** The most negative {@code wealth / peak - 1} on the path that starts at 1; never positive. */
    private static double maxDrawdown(double[] returns) {
        double wealth = 1.0;
        double peak = 1.0;
        double worst = 0.0;
        for (double r : returns) {
            wealth *= 1.0 + r;
            peak = Math.max(peak, wealth);
            worst = Math.min(worst, wealth / peak - 1.0);
        }
        return worst;
    }

    /** Sample standard deviation (n - 1); exactly zero when every value is equal. */
    private static double sampleStdev(double[] values) {
        if (allEqual(values)) {
            return 0.0;
        }
        double mean = mean(values);
        double squares = 0.0;
        for (double v : values) {
            squares += (v - mean) * (v - mean);
        }
        return Math.sqrt(squares / (values.length - 1));
    }

    private static double mean(double[] values) {
        double sum = 0.0;
        for (double v : values) {
            sum += v;
        }
        return sum / values.length;
    }

    private static boolean allEqual(double[] values) {
        for (double v : values) {
            if (v != values[0]) {
                return false;
            }
        }
        return true;
    }

    /** Number of common days and the Pearson coefficient; the coefficient is null without evidence. */
    private record Correlation(int common, Double value) {
    }

    private static Correlation correlate(NavigableMap<LocalDate, Double> first,
                                         NavigableMap<LocalDate, Double> second) {
        List<Double> xs = new ArrayList<>();
        List<Double> ys = new ArrayList<>();
        for (Map.Entry<LocalDate, Double> entry : first.entrySet()) {
            Double other = second.get(entry.getKey());
            if (other != null) {
                xs.add(entry.getValue());
                ys.add(other);
            }
        }
        int common = xs.size();
        if (common < MIN_SAMPLE) {
            return new Correlation(common, null);
        }
        return new Correlation(common, pearson(toArray(xs), toArray(ys)));
    }

    private static Double pearson(double[] xs, double[] ys) {
        if (allEqual(xs) || allEqual(ys)) {
            return null;
        }
        double meanX = mean(xs);
        double meanY = mean(ys);
        double sxx = 0.0;
        double syy = 0.0;
        double sxy = 0.0;
        for (int i = 0; i < xs.length; i++) {
            double dx = xs[i] - meanX;
            double dy = ys[i] - meanY;
            sxx += dx * dx;
            syy += dy * dy;
            sxy += dx * dy;
        }
        double denominator = Math.sqrt(sxx * syy);
        if (!(denominator > 0.0)) {
            return null;
        }
        return Math.max(-1.0, Math.min(1.0, sxy / denominator));
    }

    // ------------------------------------------------------------------ better side

    private static LinkedHashMap<String, Side> better(EntityMetrics a, EntityMetrics b) {
        LinkedHashMap<String, Side> better = new LinkedHashMap<>();
        better.put("periodReturn", higherWins(a.periodReturn(), b.periodReturn()));
        better.put("volatility", higherWins(b.volatility(), a.volatility()));
        better.put("sharpe", higherWins(a.sharpe(), b.sharpe()));
        better.put("maxDrawdown", higherWins(a.maxDrawdown(), b.maxDrawdown()));
        better.put("beta", Side.NONE);
        better.put("bestDay", higherWins(a.bestDay(), b.bestDay()));
        better.put("worstDay", higherWins(a.worstDay(), b.worstDay()));
        better.put("positiveDayRatio", higherWins(a.positiveDayRatio(), b.positiveDayRatio()));
        return better;
    }

    /** A when the first value is higher, B when the second is; NONE on a tie or a missing value. */
    private static Side higherWins(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return Side.NONE;
        }
        int comparison = a.compareTo(b);
        return comparison > 0 ? Side.A : comparison < 0 ? Side.B : Side.NONE;
    }

    // ------------------------------------------------------------------ response-level helpers

    /** The common base currency of the entities that have one; mixed when they differ. */
    private record Currency(String code, boolean mixed) {
    }

    private static Currency currencyOf(List<EntitySeries> entities) {
        Set<String> distinct = new LinkedHashSet<>();
        for (EntitySeries entity : entities) {
            if (entity.currency() != null) {
                distinct.add(entity.currency());
            }
        }
        return new Currency(distinct.size() == 1 ? distinct.iterator().next() : null, distinct.size() > 1);
    }

    private static void addCurrencyNotes(List<String> notes, Currency currency) {
        if (currency.mixed()) {
            notes.add(MIXED_CURRENCY_NOTE);
        }
    }

    private static RiskFreeRate riskFreeRateFor(Map<String, RiskFreeRate> riskFree, String currency) {
        if (riskFree == null || currency == null) {
            return null;
        }
        RiskFreeRate exact = riskFree.get(currency);
        return exact != null ? exact : riskFree.get(currency.toUpperCase(Locale.ROOT));
    }

    /** The newest series observation time among the computed entities, else the clock reading. */
    private static Instant asOf(List<EntitySeries> entities, Instant now) {
        Instant newest = null;
        for (EntitySeries entity : entities) {
            if (entity.forcedStatus() == null && entity.series().asOf() != null
                    && (newest == null || entity.series().asOf().isAfter(newest))) {
                newest = entity.series().asOf();
            }
        }
        return newest != null ? newest : now;
    }

    /**
     * All empty gives EMPTY; all available gives AVAILABLE; none available or partial gives UNAVAILABLE; anything
     * else is PARTIAL.
     */
    private static AnalyticsStatus combine(Collection<AnalyticsStatus> statuses) {
        if (statuses.stream().allMatch(s -> s == AnalyticsStatus.EMPTY)) {
            return AnalyticsStatus.EMPTY;
        }
        if (statuses.stream().allMatch(s -> s == AnalyticsStatus.AVAILABLE)) {
            return AnalyticsStatus.AVAILABLE;
        }
        if (statuses.stream().noneMatch(s -> s == AnalyticsStatus.AVAILABLE || s == AnalyticsStatus.PARTIAL)) {
            return AnalyticsStatus.UNAVAILABLE;
        }
        return AnalyticsStatus.PARTIAL;
    }

    /** A cell of a matrix, point or heatmap: empty for an empty entity, available when it holds a value. */
    private static AnalyticsStatus cellStatus(BigDecimal value, boolean empty) {
        if (empty) {
            return AnalyticsStatus.EMPTY;
        }
        return value != null ? AnalyticsStatus.AVAILABLE : AnalyticsStatus.UNAVAILABLE;
    }

    private static List<String> deduplicate(List<String> notes) {
        return List.copyOf(new LinkedHashSet<>(notes));
    }

    /** Rounds once to the wire scale, HALF_UP; null (or a non-finite result) stays null. */
    private static BigDecimal scaled(Double value, int scale) {
        if (value == null || !Double.isFinite(value)) {
            return null;
        }
        return BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP);
    }
}

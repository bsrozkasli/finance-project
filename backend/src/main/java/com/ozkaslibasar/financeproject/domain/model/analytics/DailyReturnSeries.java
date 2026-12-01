package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeMap;

/**
 * Daily time-weighted returns of one portfolio as ratios (0.05 = 5 %).
 *
 * <p>{@code returns} holds one entry per valuation date after the requested start on which something was held that
 * day or on the previous valuation date; a {@code null} value means the return is undefined that day. Dates on which
 * nothing was held then or before have no entry. {@code heldEver} is false when nothing was ever bought, and
 * {@code firstHeldDate} is then null; otherwise it is the first date anything was held, whatever the requested start.
 * {@code asOf} is the newest last observation among the held symbols priced in the base currency, and {@code null}
 * when there is none (nothing was ever held, or no held symbol has a base-currency close): the series then carries
 * no observation time and never the request time. {@code notes} explain unpriced or close-less holdings on the
 * returned dates.
 */
public record DailyReturnSeries(
        boolean heldEver,
        LocalDate firstHeldDate,
        TreeMap<LocalDate, BigDecimal> returns,
        Instant asOf,
        List<String> notes
) {
    public DailyReturnSeries {
        returns = new TreeMap<>(returns);
        notes = List.copyOf(notes);
    }
}

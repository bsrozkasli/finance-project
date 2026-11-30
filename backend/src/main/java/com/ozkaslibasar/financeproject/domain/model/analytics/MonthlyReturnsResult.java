package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Time-weighted monthly returns as ratios (0.05 = 5 %); a month without a reliable return is null. */
public record MonthlyReturnsResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<Item> items,
        int positiveMonths,
        MonthValue best,
        MonthValue worst
) {
    public MonthlyReturnsResult {
        notes = List.copyOf(notes);
        items = List.copyOf(items);
    }

    /** One calendar month, formatted {@code yyyy-MM}. */
    public record Item(String month, BigDecimal returnPct) {
    }

    public record MonthValue(String month, BigDecimal value) {
    }
}

package com.ozkaslibasar.financeproject.domain.model.risk;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Evaluated stop levels; {@code currency} is null when the portfolios do not share a base currency. */
public record StopLevelsResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal atRiskThreshold,
        BigDecimal nearThreshold,
        List<StopLevelItem> items
) {
    public StopLevelsResult {
        notes = List.copyOf(notes);
        items = List.copyOf(items);
    }

    /** The same result with at most {@code limit} items; status and notes still describe the whole set. */
    public StopLevelsResult withItemLimit(int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("limit must not be negative");
        }
        return new StopLevelsResult(status, asOf, currency, notes, atRiskThreshold, nearThreshold,
                items.subList(0, Math.min(limit, items.size())));
    }
}

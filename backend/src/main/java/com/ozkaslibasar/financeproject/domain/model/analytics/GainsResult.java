package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record GainsResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        int winners,
        int losers,
        BigDecimal net
) {
    public GainsResult {
        notes = List.copyOf(notes);
    }
}

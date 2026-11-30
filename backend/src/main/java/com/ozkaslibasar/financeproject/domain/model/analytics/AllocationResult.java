package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record AllocationResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal total,
        BigDecimal limitWeight,
        List<AllocationSlice> slices
) {
    public AllocationResult {
        notes = List.copyOf(notes);
        slices = List.copyOf(slices);
    }
}

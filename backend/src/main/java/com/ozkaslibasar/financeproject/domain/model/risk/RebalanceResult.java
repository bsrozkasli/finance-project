package com.ozkaslibasar.financeproject.domain.model.risk;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record RebalanceResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal thresholdPp,
        List<RebalanceItem> items
) {
    public RebalanceResult {
        notes = List.copyOf(notes);
        items = List.copyOf(items);
    }
}

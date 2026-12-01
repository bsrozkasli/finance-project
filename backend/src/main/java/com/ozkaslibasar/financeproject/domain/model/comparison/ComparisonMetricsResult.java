package com.ozkaslibasar.financeproject.domain.model.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Side-by-side metrics of two entities. {@code better} holds one entry per metric key, in the wire order. The
 * correlation uses scale 4 and is {@code null} without 20 common daily returns.
 */
public record ComparisonMetricsResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal riskFreeRate,
        String riskFreeSource,
        BigDecimal correlation,
        EntityMetrics a,
        EntityMetrics b,
        LinkedHashMap<String, Side> better
) {
    public ComparisonMetricsResult {
        notes = List.copyOf(notes);
        better = new LinkedHashMap<>(better);
    }
}

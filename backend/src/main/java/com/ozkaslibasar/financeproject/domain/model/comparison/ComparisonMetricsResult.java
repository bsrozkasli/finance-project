package com.ozkaslibasar.financeproject.domain.model.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Side-by-side metrics of two entities. {@code better} holds one entry per metric key, in the wire order, and is an
 * unmodifiable view of a copy that keeps that order. The correlation uses scale 4 and is {@code null} without 20
 * common daily returns.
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
        Map<String, Side> better
) {
    public ComparisonMetricsResult {
        notes = List.copyOf(notes);
        better = Collections.unmodifiableMap(new LinkedHashMap<>(better));
    }
}

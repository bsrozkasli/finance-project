package com.ozkaslibasar.financeproject.domain.model.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** One volatility and period return point per requested ref, in request order; scale 6, {@code null} when unknown. */
public record RiskReturnResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<Point> points
) {
    public RiskReturnResult {
        notes = List.copyOf(notes);
        points = List.copyOf(points);
    }

    public record Point(String ref, String label, BigDecimal volatility, BigDecimal periodReturn) {
    }
}

package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Portfolio list with cards for the requested page and an aggregate over all matching portfolios. */
public record OverviewResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        int total,
        List<Card> items,
        Aggregate aggregate
) {
    public OverviewResult {
        notes = List.copyOf(notes);
        items = List.copyOf(items);
    }

    /** One portfolio card; riskScore, riskLevel are always null until slice S2. */
    public record Card(
            long portfolioId,
            String name,
            String currency,
            boolean pinned,
            AnalyticsStatus status,
            int positionCount,
            BigDecimal value,
            BigDecimal dayChange,
            BigDecimal dayChangePct,
            BigDecimal returnPct,
            BigDecimal riskScore,
            String riskLevel,
            boolean pricingComplete
    ) {
    }

    /**
     * Totals over every matching portfolio; money fields are null when not safely summable.
     * {@code criticalRiskCount} is the number of matching portfolios with a breached stop loss; it is null only when
     * no portfolio was evaluated (an unavailable filter).
     */
    public record Aggregate(int portfolioCount, BigDecimal value, BigDecimal dayChange, BigDecimal dayChangePct,
                            Integer criticalRiskCount) {
    }
}

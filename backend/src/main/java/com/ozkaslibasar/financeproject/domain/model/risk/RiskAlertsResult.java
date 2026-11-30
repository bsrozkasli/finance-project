package com.ozkaslibasar.financeproject.domain.model.risk;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Risk alerts of one portfolio; {@code riskScore} and {@code riskLevel} stay null until the score is confirmed. */
public record RiskAlertsResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal riskScore,
        String riskLevel,
        String policyVersion,
        Counts counts,
        List<RiskAlert> items,
        List<SkippedRule> skipped
) {
    public RiskAlertsResult {
        notes = List.copyOf(notes);
        items = List.copyOf(items);
        skipped = List.copyOf(skipped);
    }

    /** Alert counts per severity; they always cover every alert, whatever the severity filter. */
    public record Counts(int critical, int warning, int info) {
    }
}

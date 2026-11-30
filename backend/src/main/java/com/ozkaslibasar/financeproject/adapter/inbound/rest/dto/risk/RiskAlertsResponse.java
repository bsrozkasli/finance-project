package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.risk.AlertAction;
import com.ozkaslibasar.financeproject.domain.model.risk.AlertSeverity;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlertCode;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlertsResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Wire shape of {@code GET /portfolios/{portfolioId}/risk-alerts} (OpenAPI {@code RiskAlerts}).
 * {@code riskScore}, {@code riskLevel} and {@code policyVersion} are always present and may be {@code null}
 * (the score awaits owner confirmation, UI2-Q6).
 */
public record RiskAlertsResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        Integer riskScore,
        String riskLevel,
        String policyVersion,
        Counts counts,
        List<Alert> items,
        List<Skipped> skipped
) {

    public static RiskAlertsResponse from(RiskAlertsResult r) {
        return new RiskAlertsResponse(r.status(), r.asOf(), r.currency(), r.notes(),
                r.riskScore() == null ? null : r.riskScore().intValue(), r.riskLevel(), r.policyVersion(),
                new Counts(r.counts().critical(), r.counts().warning(), r.counts().info()),
                r.items().stream().map(a -> new Alert(a.code(), a.severity(), a.title(), a.message(), a.symbol(),
                        a.observed(), a.limit(), a.action())).toList(),
                r.skipped().stream().map(s -> new Skipped(s.symbol(), s.rule(), s.reason())).toList());
    }

    public record Counts(int critical, int warning, int info) {
    }

    /** {@code action} is optional but never null in the frontend schema; every raised alert carries one. */
    public record Alert(
            RiskAlertCode code,
            AlertSeverity severity,
            String title,
            String message,
            String symbol,
            BigDecimal observed,
            BigDecimal limit,
            @JsonInclude(JsonInclude.Include.NON_NULL) AlertAction action
    ) {
    }

    /** A rule that could not be evaluated; {@code symbol} is null for portfolio-wide rules. */
    public record Skipped(String symbol, @JsonInclude(JsonInclude.Include.NON_NULL) RiskAlertCode rule, String reason) {
    }
}

package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskReturnResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Wire shape of {@code GET /comparison/risk-return} (OpenAPI {@code RiskReturn}); one point per requested ref. */
public record RiskReturnResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<Point> points
) {

    public static RiskReturnResponse from(RiskReturnResult r) {
        return new RiskReturnResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.points().stream()
                .map(p -> new Point(p.ref(), p.label(), p.volatility(), p.periodReturn())).toList());
    }

    public record Point(String ref, String label, BigDecimal volatility, BigDecimal periodReturn) {
    }
}

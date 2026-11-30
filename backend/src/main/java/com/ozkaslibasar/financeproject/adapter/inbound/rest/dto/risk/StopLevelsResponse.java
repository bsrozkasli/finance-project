package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelsResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Wire shape of {@code GET /portfolios/{portfolioId}/stop-levels} and {@code GET /stop-levels/upcoming}
 * (OpenAPI {@code StopLevels}). {@code currency} is null when the portfolios do not share a base currency.
 */
public record StopLevelsResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        Thresholds thresholds,
        List<StopLevelResponse> items
) {

    public static StopLevelsResponse from(StopLevelsResult r) {
        return new StopLevelsResponse(r.status(), r.asOf(), r.currency(), r.notes(),
                new Thresholds(r.atRiskThreshold(), r.nearThreshold()),
                r.items().stream().map(StopLevelResponse::from).toList());
    }

    public record Thresholds(BigDecimal atRisk, BigDecimal near) {
    }
}

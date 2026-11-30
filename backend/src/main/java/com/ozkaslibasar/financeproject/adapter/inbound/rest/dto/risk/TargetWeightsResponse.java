package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeightsResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Wire shape of {@code GET} and {@code PUT /portfolios/{portfolioId}/target-weights} (OpenAPI
 * {@code TargetWeights}). {@code isDefault} is true while the default policy supplies the targets.
 */
public record TargetWeightsResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        @JsonProperty("isDefault") boolean isDefault,
        List<Target> targets
) {

    public static TargetWeightsResponse from(TargetWeightsResult r) {
        return new TargetWeightsResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.isDefault(),
                r.targets().stream().map(t -> new Target(t.key(), t.weight())).toList());
    }

    public record Target(String key, BigDecimal weight) {
    }
}

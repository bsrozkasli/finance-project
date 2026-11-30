package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk;

import java.math.BigDecimal;
import java.util.List;

/**
 * Body of {@code PUT /portfolios/{portfolioId}/target-weights} (OpenAPI {@code TargetWeightsWrite}). {@code targets}
 * is required; key and weight rules are checked by the use case.
 */
public record TargetWeightsRequest(List<Target> targets) {

    public record Target(String key, BigDecimal weight) {
    }
}

package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Wire shape of {@code GET /portfolios/{portfolioId}/allocation}. */
public record AllocationResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal total,
        BigDecimal limitWeight,
        List<Slice> slices
) {

    public static AllocationResponse from(AllocationResult r) {
        return new AllocationResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.total(), r.limitWeight(),
                r.slices().stream().map(s -> new Slice(s.key(), s.label(), s.value(), s.weight())).toList());
    }

    public record Slice(String key, String label, BigDecimal value, BigDecimal weight) {
    }
}

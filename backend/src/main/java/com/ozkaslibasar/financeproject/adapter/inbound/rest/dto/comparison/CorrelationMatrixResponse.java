package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.comparison.CorrelationMatrixResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Wire shape of {@code GET /comparison/correlation-matrix} (OpenAPI {@code CorrelationMatrix}). {@code matrix} is
 * square and aligned with {@code labels}; a cell without evidence is {@code null}.
 */
public record CorrelationMatrixResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<String> labels,
        List<List<BigDecimal>> matrix
) {

    public static CorrelationMatrixResponse from(CorrelationMatrixResult r) {
        return new CorrelationMatrixResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.labels(), r.matrix());
    }
}

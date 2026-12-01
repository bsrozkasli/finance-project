package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnsHeatmapResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Wire shape of {@code GET /returns/heatmap} (OpenAPI {@code ReturnsHeatmap}). Every row has one value per window,
 * in window order; a window without enough history is {@code null}.
 */
public record ReturnsHeatmapResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<String> windows,
        List<Row> rows
) {

    public static ReturnsHeatmapResponse from(ReturnsHeatmapResult r) {
        return new ReturnsHeatmapResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.windows(),
                r.rows().stream().map(row -> new Row(row.ref(), row.label(), row.values())).toList());
    }

    public record Row(String ref, String label, List<BigDecimal> values) {
    }
}

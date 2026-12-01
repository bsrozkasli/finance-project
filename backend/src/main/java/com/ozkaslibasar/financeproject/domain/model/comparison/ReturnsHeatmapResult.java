package com.ozkaslibasar.financeproject.domain.model.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Period returns per ref and window, scale 6. {@code windows} echoes the requested window codes in order and every
 * row has one value per window; a window without enough history or with an undefined day is {@code null}.
 */
public record ReturnsHeatmapResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<String> windows,
        List<Row> rows
) {
    public ReturnsHeatmapResult {
        notes = List.copyOf(notes);
        windows = List.copyOf(windows);
        rows = List.copyOf(rows);
    }

    public record Row(String ref, String label, List<BigDecimal> values) {
        public Row {
            values = Collections.unmodifiableList(new ArrayList<>(values));
        }
    }
}

package com.ozkaslibasar.financeproject.domain.model.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Pearson correlation of daily returns over the last year, scale 4; a cell without evidence is {@code null}. */
public record CorrelationMatrixResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<String> labels,
        List<List<BigDecimal>> matrix
) {
    public CorrelationMatrixResult {
        notes = List.copyOf(notes);
        labels = List.copyOf(labels);
        List<List<BigDecimal>> rows = new ArrayList<>();
        for (List<BigDecimal> row : matrix) {
            rows.add(Collections.unmodifiableList(new ArrayList<>(row)));
        }
        matrix = Collections.unmodifiableList(rows);
    }
}

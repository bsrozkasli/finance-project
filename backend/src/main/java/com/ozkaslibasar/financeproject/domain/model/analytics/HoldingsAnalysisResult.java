package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.time.Instant;
import java.util.List;

public record HoldingsAnalysisResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<HoldingAnalysis> items
) {
    public HoldingsAnalysisResult {
        notes = List.copyOf(notes);
        items = List.copyOf(items);
    }
}

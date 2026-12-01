package com.ozkaslibasar.financeproject.domain.model.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.time.Instant;
import java.util.List;

/** The benchmark catalogue; empty and {@code UNAVAILABLE} while no benchmark has an approved data source. */
public record BenchmarksResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<Benchmark> items
) {
    public BenchmarksResult {
        notes = List.copyOf(notes);
        items = List.copyOf(items);
    }

    public record Benchmark(String code, String name, String kind, String currency, String source) {
    }
}

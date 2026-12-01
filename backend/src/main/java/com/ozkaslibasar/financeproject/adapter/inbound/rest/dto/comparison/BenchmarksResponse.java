package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.comparison.BenchmarksResult;

import java.time.Instant;
import java.util.List;

/**
 * Wire shape of {@code GET /benchmarks} (OpenAPI {@code listBenchmarks}): exactly {@code status}, {@code asOf} and
 * {@code items}. Unlike the other comparison answers it has no {@code currency} or {@code notes}, so the reason of an
 * {@code UNAVAILABLE} answer stays with the use case result.
 */
public record BenchmarksResponse(AnalyticsStatus status, Instant asOf, List<Item> items) {

    public static BenchmarksResponse from(BenchmarksResult r) {
        return new BenchmarksResponse(r.status(), r.asOf(), r.items().stream()
                .map(b -> new Item(b.code(), b.name(), b.kind(), b.currency(), b.source())).toList());
    }

    public record Item(String code, String name, String kind, String currency, String source) {
    }
}

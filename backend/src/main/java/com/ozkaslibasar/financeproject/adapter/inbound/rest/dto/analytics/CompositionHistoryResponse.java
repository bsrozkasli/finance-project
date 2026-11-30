package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.CompositionResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Wire shape of {@code GET /portfolios/{portfolioId}/composition-history}; dates are {@code yyyy-MM-dd}. */
public record CompositionHistoryResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<String> dates,
        List<Series> series
) {

    public static CompositionHistoryResponse from(CompositionResult r) {
        return new CompositionHistoryResponse(r.status(), r.asOf(), r.currency(), r.notes(),
                r.dates().stream().map(LocalDate::toString).toList(),
                r.series().stream().map(s -> new Series(s.key(), s.values())).toList());
    }

    public record Series(String key, List<BigDecimal> values) {
    }
}

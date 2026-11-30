package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Position value history sampled at {@code dates}; {@code values} are aligned to dates and may contain nulls. */
public record CompositionResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<LocalDate> dates,
        List<Series> series
) {
    public CompositionResult {
        notes = List.copyOf(notes);
        dates = List.copyOf(dates);
        series = List.copyOf(series);
    }

    public record Series(String key, List<BigDecimal> values) {
        public Series {
            values = Collections.unmodifiableList(new ArrayList<>(values));
        }
    }
}

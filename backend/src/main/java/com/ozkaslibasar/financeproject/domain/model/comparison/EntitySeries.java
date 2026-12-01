package com.ozkaslibasar.financeproject.domain.model.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.DailyReturnSeries;
import java.util.List;
import java.util.Objects;

/**
 * One compared entity with its daily return series.
 *
 * <p>A non-null {@code forcedStatus} (EMPTY or UNAVAILABLE) means the entity is not computed: {@code series} is then
 * null and {@code notes} carry the reason, verbatim. Otherwise {@code series} is required and {@code notes} are extra
 * caller notes, also used verbatim.
 */
public record EntitySeries(
        ComparableRef ref,
        String label,
        String currency,
        DailyReturnSeries series,
        AnalyticsStatus forcedStatus,
        List<String> notes
) {
    public EntitySeries {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(label, "label");
        notes = List.copyOf(notes);
        if (forcedStatus == null) {
            Objects.requireNonNull(series, "series is required unless the entity has a forced status");
        } else if (forcedStatus != AnalyticsStatus.EMPTY && forcedStatus != AnalyticsStatus.UNAVAILABLE) {
            throw new IllegalArgumentException("forcedStatus must be EMPTY or UNAVAILABLE, was " + forcedStatus);
        }
    }

    /** A benchmark entity: no series has an approved source (UI2-Q8), so every value stays unknown. */
    public static EntitySeries benchmark(ComparableRef ref) {
        if (ref.kind() != ComparableRef.Kind.BENCHMARK) {
            throw new IllegalArgumentException("not a benchmark ref: " + ref);
        }
        return new EntitySeries(ref, ref.benchmarkCode(), null, null, AnalyticsStatus.UNAVAILABLE,
                List.of(ref + ": no benchmark series has an approved source (UI2-Q8)"));
    }
}

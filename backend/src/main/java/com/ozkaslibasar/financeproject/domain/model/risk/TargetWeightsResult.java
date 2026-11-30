package com.ozkaslibasar.financeproject.domain.model.risk;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.time.Instant;
import java.util.List;

/** Target weights of one portfolio; {@code isDefault} is true when the default policy supplied them. */
public record TargetWeightsResult(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        boolean isDefault,
        List<TargetWeight> targets
) {
    public TargetWeightsResult {
        notes = List.copyOf(notes);
        targets = List.copyOf(targets);
    }
}

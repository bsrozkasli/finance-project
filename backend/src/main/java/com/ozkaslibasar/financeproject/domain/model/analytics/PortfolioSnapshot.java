package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.Objects;
import java.util.List;

public record PortfolioSnapshot(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        List<ValuedHolding> holdings,
        BigDecimal value,
        BigDecimal dayChange,
        BigDecimal dayChangePct,
        BigDecimal unrealizedPnl,
        BigDecimal unrealizedPnlPct
) {
    public PortfolioSnapshot {
        notes = List.copyOf(notes);
        holdings = List.copyOf(holdings);
    }

    /** Latest priceDate among priced holdings; null when none is priced. */
    public LocalDate priceDate() {
        return holdings.stream().map(ValuedHolding::priceDate).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
    }
}

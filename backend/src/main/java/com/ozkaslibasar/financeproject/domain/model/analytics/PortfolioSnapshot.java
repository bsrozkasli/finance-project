package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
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
}

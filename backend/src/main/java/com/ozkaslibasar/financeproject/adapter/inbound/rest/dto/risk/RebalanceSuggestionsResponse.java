package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceDirection;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Wire shape of {@code GET /portfolios/{portfolioId}/rebalance-suggestions} (OpenAPI {@code RebalanceSuggestions}).
 * Informational only: no quantity and no order. {@code current}, {@code gapPp}, {@code direction} and
 * {@code notionalToClose} are explicit {@code null} where the evidence is missing, always for the {@code CASH} row.
 */
public record RebalanceSuggestionsResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal thresholdPp,
        List<Item> items
) {

    public static RebalanceSuggestionsResponse from(RebalanceResult r) {
        return new RebalanceSuggestionsResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.thresholdPp(),
                r.items().stream().map(i -> new Item(i.key(), i.target(), i.current(), i.gapPp(), i.direction(),
                        i.notionalToClose())).toList());
    }

    public record Item(
            String key,
            BigDecimal target,
            BigDecimal current,
            BigDecimal gapPp,
            RebalanceDirection direction,
            BigDecimal notionalToClose
    ) {
    }
}

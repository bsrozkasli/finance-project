package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.OverviewResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Wire shape of {@code GET /portfolios/overview} (OpenAPI {@code PortfolioOverview}). */
public record PortfolioOverviewResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        int total,
        List<Card> items,
        Aggregate aggregate
) {

    public static PortfolioOverviewResponse from(OverviewResult r) {
        return new PortfolioOverviewResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.total(),
                r.items().stream().map(Card::from).toList(),
                new Aggregate(r.aggregate().portfolioCount(), r.aggregate().value(), r.aggregate().dayChange(),
                        r.aggregate().dayChangePct(), r.aggregate().criticalRiskCount()));
    }

    /** {@code market} is omitted until instrument identity exists (the frontend schema rejects null). */
    public record Card(
            long portfolioId,
            String name,
            boolean pinned,
            int positionCount,
            @JsonInclude(JsonInclude.Include.NON_NULL) String market,
            BigDecimal value,
            BigDecimal dayChange,
            BigDecimal dayChangePct,
            BigDecimal returnPct,
            Integer riskScore,
            String riskLevel,
            boolean pricingComplete
    ) {
        static Card from(OverviewResult.Card c) {
            return new Card(c.portfolioId(), c.name(), c.pinned(), c.positionCount(), null, c.value(), c.dayChange(),
                    c.dayChangePct(), c.returnPct(), c.riskScore() == null ? null : c.riskScore().intValue(),
                    c.riskLevel(), c.pricingComplete());
        }
    }

    /** {@code criticalRiskCount} is omitted when no portfolio was evaluated (the frontend schema rejects null). */
    public record Aggregate(
            int portfolioCount,
            BigDecimal value,
            BigDecimal dayChange,
            BigDecimal dayChangePct,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer criticalRiskCount
    ) {
    }
}

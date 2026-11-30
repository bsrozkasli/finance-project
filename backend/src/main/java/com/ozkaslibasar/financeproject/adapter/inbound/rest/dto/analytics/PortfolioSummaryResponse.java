package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSummaryResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.ValuedHolding;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Wire shape of {@code GET /portfolios/{portfolioId}/summary}; {@code cash} is always null (not modelled). */
public record PortfolioSummaryResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        long portfolioId,
        BigDecimal value,
        BigDecimal cash,
        BigDecimal dayChange,
        BigDecimal dayChangePct,
        BigDecimal unrealizedPnl,
        BigDecimal unrealizedPnlPct,
        BigDecimal realizedPnlYtd,
        boolean pricingComplete,
        List<String> unpricedSymbols
) {

    public static PortfolioSummaryResponse from(long portfolioId, PortfolioSummaryResult r) {
        PortfolioSnapshot s = r.snapshot();
        boolean complete = s.status() == AnalyticsStatus.AVAILABLE || s.status() == AnalyticsStatus.EMPTY;
        return new PortfolioSummaryResponse(s.status(), s.asOf(), s.currency(), s.notes(), portfolioId, s.value(),
                null, s.dayChange(), s.dayChangePct(), s.unrealizedPnl(), s.unrealizedPnlPct(), r.realizedPnlYtd(),
                complete, s.holdings().stream().filter(h -> !h.priced()).map(ValuedHolding::symbol).toList());
    }
}

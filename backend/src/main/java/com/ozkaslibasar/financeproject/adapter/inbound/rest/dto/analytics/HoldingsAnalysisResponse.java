package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingAnalysis;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsAnalysisResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Wire shape of {@code GET /portfolios/{portfolioId}/holdings/analysis}; {@code cashWeight} is always null. */
public record HoldingsAnalysisResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal cashWeight,
        List<Row> items
) {

    public static HoldingsAnalysisResponse from(HoldingsAnalysisResult r) {
        return new HoldingsAnalysisResponse(r.status(), r.asOf(), r.currency(), r.notes(), null,
                r.items().stream().map(Row::from).toList());
    }

    /** {@code weightDelta1M} is in percentage points; every other fraction is a ratio. */
    public record Row(
            String symbol,
            String name,
            String sector,
            BigDecimal quantity,
            BigDecimal avgCost,
            BigDecimal price,
            BigDecimal value,
            BigDecimal weight,
            BigDecimal weightDelta1M,
            BigDecimal return1D,
            BigDecimal return1W,
            BigDecimal return1M,
            BigDecimal pnl,
            BigDecimal pnlPct
    ) {
        static Row from(HoldingAnalysis h) {
            return new Row(h.symbol(), h.name(), h.sector(), h.quantity(), h.avgCost(), h.price(), h.value(),
                    h.weight(), h.weightDelta1M(), h.return1D(), h.return1W(), h.return1M(), h.pnl(), h.pnlPct());
        }
    }
}

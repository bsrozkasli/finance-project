package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.GainsResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Wire shape of {@code GET /portfolios/{portfolioId}/gains}. */
public record GainsResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        int winners,
        int losers,
        BigDecimal net,
        List<Item> items
) {

    public static GainsResponse from(GainsResult r) {
        return new GainsResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.winners(), r.losers(), r.net(),
                r.items().stream().map(i -> new Item(i.symbol(), i.pnl(), i.pnlPct())).toList());
    }

    public record Item(String symbol, BigDecimal pnl, BigDecimal pnlPct) {
    }
}

package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.MonthlyReturnsResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Wire shape of {@code GET /portfolios/{portfolioId}/monthly-returns}; months are {@code yyyy-MM}. */
public record MonthlyReturnsResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        int positiveMonths,
        MonthValue best,
        MonthValue worst,
        List<Item> items
) {

    public static MonthlyReturnsResponse from(MonthlyReturnsResult r) {
        return new MonthlyReturnsResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.positiveMonths(),
                monthValue(r.best()), monthValue(r.worst()),
                r.items().stream().map(i -> new Item(i.month(), i.returnPct())).toList());
    }

    private static MonthValue monthValue(MonthlyReturnsResult.MonthValue v) {
        return v == null ? null : new MonthValue(v.month(), v.value());
    }

    public record MonthValue(String month, BigDecimal value) {
    }

    public record Item(String month, BigDecimal returnPct) {
    }
}

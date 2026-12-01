package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonMetricsResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.EntityMetrics;
import com.ozkaslibasar.financeproject.domain.model.comparison.Side;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wire shape of {@code GET /comparison/metrics} (OpenAPI {@code ComparisonMetrics}). Every field is always present;
 * a value without evidence is {@code null}. {@code better} is an object keyed by metric name, in the wire order.
 */
public record ComparisonMetricsResponse(
        AnalyticsStatus status,
        Instant asOf,
        String currency,
        List<String> notes,
        BigDecimal riskFreeRate,
        String riskFreeSource,
        BigDecimal correlation,
        Entity a,
        Entity b,
        Map<String, Side> better
) {

    public static ComparisonMetricsResponse from(ComparisonMetricsResult r) {
        return new ComparisonMetricsResponse(r.status(), r.asOf(), r.currency(), r.notes(), r.riskFreeRate(),
                r.riskFreeSource(), r.correlation(), Entity.from(r.a()), Entity.from(r.b()),
                new LinkedHashMap<>(r.better()));
    }

    /** Metrics of one compared entity (OpenAPI {@code EntityMetrics}). */
    public record Entity(
            String ref,
            String label,
            BigDecimal periodReturn,
            BigDecimal volatility,
            BigDecimal sharpe,
            BigDecimal maxDrawdown,
            BigDecimal beta,
            BigDecimal bestDay,
            BigDecimal worstDay,
            BigDecimal positiveDayRatio
    ) {

        static Entity from(EntityMetrics m) {
            return new Entity(m.ref(), m.label(), m.periodReturn(), m.volatility(), m.sharpe(), m.maxDrawdown(),
                    m.beta(), m.bestDay(), m.worstDay(), m.positiveDayRatio());
        }
    }
}

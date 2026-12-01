package com.ozkaslibasar.financeproject.domain.model.comparison;

import java.math.BigDecimal;

/**
 * Risk and return metrics of one compared entity over the period window. Fractions (returns, volatility, drawdown,
 * day statistics, ratio) use scale 6, {@code sharpe} scale 4; any value without enough evidence is {@code null}.
 */
public record EntityMetrics(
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
}

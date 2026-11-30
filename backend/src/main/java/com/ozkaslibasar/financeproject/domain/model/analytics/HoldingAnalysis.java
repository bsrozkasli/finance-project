package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;

/** One row of the holdings analysis; fractions are ratios, {@code weightDelta1M} is in percentage points. */
public record HoldingAnalysis(
        String symbol,
        String name,
        String sector,
        BigDecimal quantity,
        BigDecimal avgCost,
        BigDecimal price,
        BigDecimal value,
        BigDecimal weight,
        BigDecimal dayChange,
        BigDecimal return1D,
        BigDecimal return1W,
        BigDecimal return1M,
        BigDecimal pnl,
        BigDecimal pnlPct,
        BigDecimal weightDelta1M
) {
}

package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;

/** The valued portfolio snapshot plus the realized P&L of the current year. */
public record PortfolioSummaryResult(PortfolioSnapshot snapshot, BigDecimal realizedPnlYtd) {
}

package com.ozkaslibasar.financeproject.domain.model.risk;

import java.math.BigDecimal;

/**
 * A stored stop row for one (portfolio, symbol). Either level may be null, but never both; each stored level is
 * positive. The symbol is stored trimmed and upper-cased.
 */
public record StoredStopLevel(long portfolioId, String symbol, BigDecimal stopLoss, BigDecimal takeProfit) {
}

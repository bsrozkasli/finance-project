package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk;

import java.math.BigDecimal;

/**
 * Body of {@code PUT /portfolios/{portfolioId}/positions/{symbol}/stop-levels}. The body replaces both levels; a
 * {@code null} or absent field clears that level. Rule checks (at least one level, positive values, open position)
 * belong to the use case.
 */
public record StopLevelsRequest(BigDecimal stopLoss, BigDecimal takeProfit) {
}

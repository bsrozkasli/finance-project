package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;

/** Unrealized result of one holding; both figures are null when the holding is unpriced. */
public record GainItem(String symbol, BigDecimal pnl, BigDecimal pnlPct) {
}

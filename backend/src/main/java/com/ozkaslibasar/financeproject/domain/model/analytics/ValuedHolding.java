package com.ozkaslibasar.financeproject.domain.model.analytics;

import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import java.math.BigDecimal;
import java.time.LocalDate;

/** A holding with its latest valuation; price-derived fields are null when the holding is unpriced. */
public record ValuedHolding(
        String symbol,
        PortfolioAssetType assetType,
        BigDecimal quantity,
        BigDecimal avgCost,
        BigDecimal costBasis,
        String currency,
        PriceSeries series,
        BigDecimal price,
        BigDecimal previousClose,
        LocalDate priceDate,
        BigDecimal value,
        BigDecimal dayChange,
        BigDecimal pnl,
        BigDecimal pnlPct
) {
    public boolean priced() {
        return value != null;
    }
}

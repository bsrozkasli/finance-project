package com.ozkaslibasar.financeproject.domain.model.risk;

import java.math.BigDecimal;

/**
 * One stored level evaluated against the holding's last close. {@code distance} is signed (scale 6) and positive
 * while there is room left before the level; {@code price} and {@code distance} are null with status {@code NA} when
 * the holding has no usable close.
 */
public record StopLevelItem(
        long portfolioId,
        String portfolioName,
        String symbol,
        StopLevelType type,
        BigDecimal price,
        BigDecimal level,
        BigDecimal distance,
        StopStatus status
) {
}

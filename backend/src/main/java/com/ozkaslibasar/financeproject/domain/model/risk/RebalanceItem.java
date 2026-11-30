package com.ozkaslibasar.financeproject.domain.model.risk;

import java.math.BigDecimal;

/**
 * Target versus current weight of one key. {@code gapPp} is in percentage points (scale 4) and
 * {@code notionalToClose} is signed money (positive means increase); both, {@code current} and {@code direction}
 * are null when they cannot be computed, which is always the case for the {@code CASH} row.
 */
public record RebalanceItem(
        String key,
        BigDecimal target,
        BigDecimal current,
        BigDecimal gapPp,
        RebalanceDirection direction,
        BigDecimal notionalToClose
) {
}

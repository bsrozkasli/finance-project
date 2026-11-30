package com.ozkaslibasar.financeproject.domain.model.risk;

import java.math.BigDecimal;

/** A target weight for one key, which is a symbol or {@code CASH}; the weight is a fraction in [0, 1]. */
public record TargetWeight(String key, BigDecimal weight) {
}

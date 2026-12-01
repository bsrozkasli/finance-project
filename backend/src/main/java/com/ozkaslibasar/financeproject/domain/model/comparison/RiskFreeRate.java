package com.ozkaslibasar.financeproject.domain.model.comparison;

import java.math.BigDecimal;
import java.util.Objects;

/** Configured annual risk-free rate of one currency as a decimal (0.05 = 5 %), with the source it came from. */
public record RiskFreeRate(BigDecimal annualRate, String source) {
    public RiskFreeRate {
        Objects.requireNonNull(annualRate, "annualRate");
        Objects.requireNonNull(source, "source");
    }
}

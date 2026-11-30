package com.ozkaslibasar.financeproject.domain.model.risk;

import java.math.BigDecimal;

/** One raised alert; {@code symbol}, {@code observed} and {@code limit} are null when the rule has no such value. */
public record RiskAlert(
        RiskAlertCode code,
        AlertSeverity severity,
        String title,
        String message,
        String symbol,
        BigDecimal observed,
        BigDecimal limit,
        AlertAction action
) {
}

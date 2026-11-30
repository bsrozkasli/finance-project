package com.ozkaslibasar.financeproject.domain.model.risk;

/**
 * Rule codes of the risk policy. Declaration order is the sort order of alerts and skipped rules. Only
 * {@code STOP_BREACHED}, {@code STOP_AT_RISK}, {@code HOLDING_CONCENTRATION}, {@code SECTOR_CONCENTRATION},
 * {@code DEEP_LOSS} and {@code UPCOMING_EARNINGS} can raise an alert; the others are reported as skipped.
 */
public enum RiskAlertCode {
    STOP_BREACHED,
    STOP_AT_RISK,
    HOLDING_CONCENTRATION,
    SECTOR_CONCENTRATION,
    DEEP_LOSS,
    HIGH_BETA,
    LOW_CASH,
    IDLE_CASH,
    UPCOMING_EARNINGS
}

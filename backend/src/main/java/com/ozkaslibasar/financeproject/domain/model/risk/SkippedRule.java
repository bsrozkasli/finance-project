package com.ozkaslibasar.financeproject.domain.model.risk;

/** A rule that could not be evaluated for lack of evidence; a skipped rule is never a pass. */
public record SkippedRule(String symbol, RiskAlertCode rule, String reason) {
}

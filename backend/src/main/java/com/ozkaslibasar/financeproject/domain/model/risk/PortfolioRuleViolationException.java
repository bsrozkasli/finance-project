package com.ozkaslibasar.financeproject.domain.model.risk;

/** A request broke a portfolio rule (stop level or target weight validation); the message is safe to show. */
public class PortfolioRuleViolationException extends RuntimeException {

    public PortfolioRuleViolationException(String message) {
        super(message);
    }
}

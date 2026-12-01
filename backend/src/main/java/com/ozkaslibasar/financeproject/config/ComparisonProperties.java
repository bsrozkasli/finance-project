package com.ozkaslibasar.financeproject.config;

import com.ozkaslibasar.financeproject.domain.model.comparison.RiskFreeRate;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the portfolio comparison. {@code comparison.risk-free.<CCY>.rate} is the annual risk-free rate of one
 * currency as a decimal (0.05 = 5 %) and {@code comparison.risk-free.<CCY>.source} names where it comes from. Nothing
 * is configured by default, so Sharpe stays {@code null} until an operator supplies a rate and its source.
 *
 * <p>Currency keys are upper-cased. A rate outside {@code [-1, 1]}, a missing rate, a blank source or two keys that
 * differ only in case fail the startup with an {@link IllegalStateException}.
 *
 * @param riskFree rate and source per currency; never null
 */
@ConfigurationProperties("comparison")
public record ComparisonProperties(Map<String, RiskFree> riskFree) {

    private static final BigDecimal MIN_RATE = BigDecimal.ONE.negate();
    private static final BigDecimal MAX_RATE = BigDecimal.ONE;

    /** One configured risk-free rate. */
    public record RiskFree(BigDecimal rate, String source) {
    }

    public ComparisonProperties {
        Map<String, RiskFree> normalized = new LinkedHashMap<>();
        if (riskFree != null) {
            riskFree.forEach((currency, entry) -> {
                String key = currency == null ? "" : currency.trim().toUpperCase(Locale.ROOT);
                String prefix = "comparison.risk-free." + key;
                if (key.isEmpty()) {
                    throw new IllegalStateException("comparison.risk-free needs a currency code as key");
                }
                if (entry == null || entry.rate() == null) {
                    throw new IllegalStateException(prefix + ".rate is required");
                }
                if (entry.rate().compareTo(MIN_RATE) < 0 || entry.rate().compareTo(MAX_RATE) > 0) {
                    throw new IllegalStateException(
                            prefix + ".rate must be between -1 and 1 (a decimal, 0.05 = 5 %) but was "
                                    + entry.rate().toPlainString());
                }
                if (entry.source() == null || entry.source().isBlank()) {
                    throw new IllegalStateException(prefix + ".source must not be blank");
                }
                if (normalized.put(key, new RiskFree(entry.rate(), entry.source().trim())) != null) {
                    throw new IllegalStateException(prefix + " is configured more than once");
                }
            });
        }
        riskFree = Collections.unmodifiableMap(normalized);
    }

    /** The configured rates in the form the comparison use case takes: upper-case currency code to rate and source. */
    public Map<String, RiskFreeRate> riskFreeRates() {
        Map<String, RiskFreeRate> rates = new LinkedHashMap<>();
        riskFree.forEach((currency, entry) -> rates.put(currency, new RiskFreeRate(entry.rate(), entry.source())));
        return Collections.unmodifiableMap(rates);
    }
}

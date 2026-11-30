package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;

/** Daily closes of one symbol, ascending by date; {@code lastObservedAt} is when the newest close was observed. */
public record PriceSeries(String symbol, String currency, TreeMap<LocalDate, BigDecimal> closes, Instant lastObservedAt) {

    public PriceSeries {
        closes = closes == null ? new TreeMap<>() : new TreeMap<>(closes);
    }

    public boolean isEmpty() {
        return closes.isEmpty();
    }

    public LocalDate lastDate() {
        return closes.isEmpty() ? null : closes.lastKey();
    }

    public BigDecimal lastClose() {
        return closes.isEmpty() ? null : closes.lastEntry().getValue();
    }

    /** The close before the latest one, or null when the series has fewer than two closes. */
    public BigDecimal previousClose() {
        if (closes.size() < 2) {
            return null;
        }
        return closes.lowerEntry(closes.lastKey()).getValue();
    }

    /** The close on {@code date} or the latest one before it; null when none exists. */
    public BigDecimal floorClose(LocalDate date) {
        Map.Entry<LocalDate, BigDecimal> entry = closes.floorEntry(date);
        return entry == null ? null : entry.getValue();
    }
}

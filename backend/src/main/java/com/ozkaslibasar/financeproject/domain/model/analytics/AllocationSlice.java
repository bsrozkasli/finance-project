package com.ozkaslibasar.financeproject.domain.model.analytics;

import java.math.BigDecimal;

public record AllocationSlice(String key, String label, BigDecimal value, BigDecimal weight) {
}

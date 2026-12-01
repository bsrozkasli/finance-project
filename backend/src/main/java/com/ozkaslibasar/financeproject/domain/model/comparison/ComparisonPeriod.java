package com.ozkaslibasar.financeproject.domain.model.comparison;

import java.time.LocalDate;

/** Look-back period of the comparison metrics; its window ends on the anchor date. */
public enum ComparisonPeriod {
    M1("1M", 1),
    M3("3M", 3),
    M6("6M", 6),
    Y1("1Y", 12);

    private final String code;
    private final int months;

    ComparisonPeriod(String code, int months) {
        this.code = code;
        this.months = months;
    }

    /** The wire code, for example {@code 1Y}. */
    public String code() {
        return code;
    }

    public int months() {
        return months;
    }

    /** The window start: calendar months before the anchor. The window holds the returns dated after it. */
    public LocalDate start(LocalDate anchor) {
        return anchor.minusMonths(months);
    }

    public static ComparisonPeriod fromCode(String raw) {
        for (ComparisonPeriod period : values()) {
            if (period.code.equals(raw)) {
                return period;
            }
        }
        throw new IllegalArgumentException("invalid period " + raw);
    }
}

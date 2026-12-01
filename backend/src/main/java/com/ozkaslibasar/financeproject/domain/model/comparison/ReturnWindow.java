package com.ozkaslibasar.financeproject.domain.model.comparison;

import java.time.LocalDate;

/** Return window of the heatmap; it ends on the anchor date and holds the returns dated after its start. */
public enum ReturnWindow {
    D1("1D"),
    W1("1W"),
    M1("1M"),
    M3("3M"),
    M6("6M"),
    Y1("1Y"),
    YTD("YTD");

    private final String code;

    ReturnWindow(String code) {
        this.code = code;
    }

    /** The wire code, for example {@code YTD}. */
    public String code() {
        return code;
    }

    public LocalDate start(LocalDate anchor) {
        return switch (this) {
            case D1 -> anchor.minusDays(1);
            case W1 -> anchor.minusDays(7);
            case M1 -> anchor.minusMonths(1);
            case M3 -> anchor.minusMonths(3);
            case M6 -> anchor.minusMonths(6);
            case Y1 -> anchor.minusYears(1);
            case YTD -> LocalDate.of(anchor.getYear() - 1, 12, 31);
        };
    }

    public static ReturnWindow fromCode(String raw) {
        for (ReturnWindow window : values()) {
            if (window.code.equals(raw)) {
                return window;
            }
        }
        throw new IllegalArgumentException("invalid window " + raw);
    }
}

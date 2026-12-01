package com.ozkaslibasar.financeproject.domain.model.comparison;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reference to a comparable entity: every portfolio together ({@code ALL}), one portfolio ({@code PORTFOLIO:<id>}) or
 * a benchmark ({@code BENCHMARK:<CODE>}). {@link #toString()} is the canonical wire form.
 */
public record ComparableRef(Kind kind, Long portfolioId, String benchmarkCode) {

    public enum Kind { ALL, PORTFOLIO, BENCHMARK }

    private static final int MAX_REFS = 10;
    private static final String LIST_SIZE_MESSAGE = "refs must contain 1 to 10 entries";
    private static final Pattern PORTFOLIO = Pattern.compile("PORTFOLIO:([0-9]{1,18})");
    private static final Pattern BENCHMARK = Pattern.compile("BENCHMARK:([A-Za-z0-9]{1,16})");

    public static final ComparableRef ALL = new ComparableRef(Kind.ALL, null, null);

    public ComparableRef {
        Objects.requireNonNull(kind, "kind");
        boolean valid = switch (kind) {
            case ALL -> portfolioId == null && benchmarkCode == null;
            case PORTFOLIO -> portfolioId != null && portfolioId >= 1 && benchmarkCode == null;
            case BENCHMARK -> portfolioId == null && benchmarkCode != null
                    && benchmarkCode.matches("[A-Z0-9]{1,16}");
        };
        if (!valid) {
            throw new IllegalArgumentException("invalid ref " + kind + ":" + portfolioId + ":" + benchmarkCode);
        }
    }

    public static ComparableRef portfolio(long id) {
        return new ComparableRef(Kind.PORTFOLIO, id, null);
    }

    /** A benchmark ref; the code is upper-cased, independent of the default locale. */
    public static ComparableRef benchmark(String code) {
        if (code == null || !code.matches("[A-Za-z0-9]{1,16}")) {
            throw new IllegalArgumentException("invalid ref BENCHMARK:" + code);
        }
        return new ComparableRef(Kind.BENCHMARK, null, code.toUpperCase(Locale.ROOT));
    }

    /** Parses one ref; anything outside the grammar throws {@code IllegalArgumentException("invalid ref <raw>")}. */
    public static ComparableRef parse(String raw) {
        if (raw != null) {
            if (raw.equals("ALL")) {
                return ALL;
            }
            Matcher portfolio = PORTFOLIO.matcher(raw);
            if (portfolio.matches()) {
                long id = Long.parseLong(portfolio.group(1));
                if (id >= 1) {
                    return portfolio(id);
                }
            }
            Matcher benchmark = BENCHMARK.matcher(raw);
            if (benchmark.matches()) {
                return benchmark(benchmark.group(1));
            }
        }
        throw new IllegalArgumentException("invalid ref " + raw);
    }

    /**
     * Parses a comma-separated list of 1 to 10 refs, trimming each item and keeping order and duplicates; a list of
     * another size throws {@code IllegalArgumentException("refs must contain 1 to 10 entries")}.
     */
    public static List<ComparableRef> parseList(String csv) {
        if (csv == null || csv.isBlank()) {
            throw new IllegalArgumentException(LIST_SIZE_MESSAGE);
        }
        String[] items = csv.split(",", -1);
        if (items.length > MAX_REFS) {
            throw new IllegalArgumentException(LIST_SIZE_MESSAGE);
        }
        List<ComparableRef> refs = new ArrayList<>();
        for (String item : items) {
            refs.add(parse(item.trim()));
        }
        return List.copyOf(refs);
    }

    @Override
    public String toString() {
        return switch (kind) {
            case ALL -> "ALL";
            case PORTFOLIO -> "PORTFOLIO:" + portfolioId;
            case BENCHMARK -> "BENCHMARK:" + benchmarkCode;
        };
    }
}

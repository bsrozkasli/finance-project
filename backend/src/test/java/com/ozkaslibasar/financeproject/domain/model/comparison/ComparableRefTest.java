package com.ozkaslibasar.financeproject.domain.model.comparison;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Grammar of refs, periods and windows, and the window start dates. */
class ComparableRefTest {

    private static final LocalDate ANCHOR = LocalDate.parse("2026-03-31");

    @Test
    void parsesAllToItsCanonicalForm() {
        ComparableRef ref = ComparableRef.parse("ALL");

        assertThat(ref.kind()).isEqualTo(ComparableRef.Kind.ALL);
        assertThat(ref).isEqualTo(ComparableRef.ALL);
        assertThat(ref.toString()).isEqualTo("ALL");
    }

    @Test
    void parsesPortfolioIdsAndDropsLeadingZeros() {
        ComparableRef ref = ComparableRef.parse("PORTFOLIO:12");

        assertThat(ref.kind()).isEqualTo(ComparableRef.Kind.PORTFOLIO);
        assertThat(ref.portfolioId()).isEqualTo(12L);
        assertThat(ref.toString()).isEqualTo("PORTFOLIO:12");
        assertThat(ComparableRef.parse("PORTFOLIO:007").toString()).isEqualTo("PORTFOLIO:7");
    }

    @Test
    void parsesBenchmarkCodesUpperCased() {
        ComparableRef ref = ComparableRef.parse("BENCHMARK:bist100");

        assertThat(ref.kind()).isEqualTo(ComparableRef.Kind.BENCHMARK);
        assertThat(ref.benchmarkCode()).isEqualTo("BIST100");
        assertThat(ref.toString()).isEqualTo("BENCHMARK:BIST100");
        assertThat(ComparableRef.parse("BENCHMARK:ABCDEFGHIJKLMNOP").benchmarkCode()).hasSize(16);
    }

    @Test
    void upperCasingDoesNotDependOnTheDefaultLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));

            assertThat(ComparableRef.parse("BENCHMARK:bist100").toString()).isEqualTo("BENCHMARK:BIST100");
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void refsWithEqualMeaningAreEqual() {
        assertThat(ComparableRef.parse("BENCHMARK:bist100")).isEqualTo(ComparableRef.parse("BENCHMARK:BIST100"));
        assertThat(ComparableRef.parse("PORTFOLIO:3")).isEqualTo(ComparableRef.portfolio(3));
        assertThat(ComparableRef.parse("PORTFOLIO:3")).isNotEqualTo(ComparableRef.parse("PORTFOLIO:4"));
    }

    @Test
    void rejectsMalformedRefsWithTheRawValue() {
        for (String raw : new String[] {"PORTFOLIO:0", "PORTFOLIO:x", "PORTFOLIO:", "PORTFOLIO:-1",
                "PORTFOLIO:99999999999999999999", "BENCHMARK:", "BENCHMARK:TOO-LONG-CODE-12345",
                "BENCHMARK:ABCDEFGHIJKLMNOPQ", "FOO", "", "all", " ALL", "portfolio:1"}) {
            assertThatThrownBy(() -> ComparableRef.parse(raw))
                    .as("ref '%s'", raw)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("invalid ref " + raw);
        }
        assertThatThrownBy(() -> ComparableRef.parse(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("invalid ref null");
    }

    @Test
    void parsesARefListTrimmedKeepingOrderAndDuplicates() {
        List<ComparableRef> refs = ComparableRef.parseList("PORTFOLIO:2, ALL ,PORTFOLIO:2,BENCHMARK:xu");

        assertThat(refs).extracting(ComparableRef::toString)
                .containsExactly("PORTFOLIO:2", "ALL", "PORTFOLIO:2", "BENCHMARK:XU");
    }

    @Test
    void aRefListHoldsOneToTenEntries() {
        assertThat(ComparableRef.parseList("ALL")).hasSize(1);
        assertThat(ComparableRef.parseList("ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL")).hasSize(10);

        for (String csv : new String[] {null, "", "   ", "ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL"}) {
            assertThatThrownBy(() -> ComparableRef.parseList(csv))
                    .as("refs '%s'", csv)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("refs must contain 1 to 10 entries");
        }
        assertThatThrownBy(() -> ComparableRef.parseList("ALL,,ALL"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("invalid ref ");
    }

    @Test
    void periodCodesRoundTripAndExposeMonths() {
        assertThat(ComparisonPeriod.fromCode("1M")).isEqualTo(ComparisonPeriod.M1);
        assertThat(ComparisonPeriod.fromCode("3M")).isEqualTo(ComparisonPeriod.M3);
        assertThat(ComparisonPeriod.fromCode("6M")).isEqualTo(ComparisonPeriod.M6);
        assertThat(ComparisonPeriod.fromCode("1Y")).isEqualTo(ComparisonPeriod.Y1);
        assertThat(ComparisonPeriod.values()).extracting(ComparisonPeriod::code)
                .containsExactly("1M", "3M", "6M", "1Y");
        assertThat(ComparisonPeriod.values()).extracting(ComparisonPeriod::months)
                .containsExactly(1, 3, 6, 12);
    }

    @Test
    void rejectsUnknownPeriods() {
        for (String raw : new String[] {"1D", "YTD", "2Y", "1y", "", "ALL"}) {
            assertThatThrownBy(() -> ComparisonPeriod.fromCode(raw))
                    .as("period '%s'", raw)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("invalid period " + raw);
        }
        assertThatThrownBy(() -> ComparisonPeriod.fromCode(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("invalid period null");
    }

    @Test
    void windowCodesRoundTrip() {
        assertThat(ReturnWindow.values()).extracting(ReturnWindow::code)
                .containsExactly("1D", "1W", "1M", "3M", "6M", "1Y", "YTD");
        for (ReturnWindow window : ReturnWindow.values()) {
            assertThat(ReturnWindow.fromCode(window.code())).isEqualTo(window);
        }
    }

    @Test
    void rejectsUnknownWindows() {
        for (String raw : new String[] {"5D", "2Y", "ytd", "", "ALL"}) {
            assertThatThrownBy(() -> ReturnWindow.fromCode(raw))
                    .as("window '%s'", raw)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("invalid window " + raw);
        }
        assertThatThrownBy(() -> ReturnWindow.fromCode(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("invalid window null");
    }

    @Test
    void windowStartsFollowTheCalendarFromTheAnchor() {
        assertThat(ReturnWindow.D1.start(ANCHOR)).isEqualTo(LocalDate.parse("2026-03-30"));
        assertThat(ReturnWindow.W1.start(ANCHOR)).isEqualTo(LocalDate.parse("2026-03-24"));
        assertThat(ReturnWindow.M1.start(ANCHOR)).isEqualTo(LocalDate.parse("2026-02-28"));
        assertThat(ReturnWindow.M3.start(ANCHOR)).isEqualTo(LocalDate.parse("2025-12-31"));
        assertThat(ReturnWindow.M6.start(ANCHOR)).isEqualTo(LocalDate.parse("2025-09-30"));
        assertThat(ReturnWindow.Y1.start(ANCHOR)).isEqualTo(LocalDate.parse("2025-03-31"));
        assertThat(ReturnWindow.YTD.start(ANCHOR)).isEqualTo(LocalDate.parse("2025-12-31"));
    }

    @Test
    void periodStartsMatchTheSameWindowStarts() {
        assertThat(ComparisonPeriod.M1.start(ANCHOR)).isEqualTo(LocalDate.parse("2026-02-28"));
        assertThat(ComparisonPeriod.M3.start(ANCHOR)).isEqualTo(LocalDate.parse("2025-12-31"));
        assertThat(ComparisonPeriod.M6.start(ANCHOR)).isEqualTo(LocalDate.parse("2025-09-30"));
        assertThat(ComparisonPeriod.Y1.start(ANCHOR)).isEqualTo(LocalDate.parse("2025-03-31"));
    }

    @Test
    void windowStartsHandleLeapDayAndYearBoundaries() {
        LocalDate leapDay = LocalDate.parse("2028-02-29");

        assertThat(ReturnWindow.Y1.start(leapDay)).isEqualTo(LocalDate.parse("2027-02-28"));
        assertThat(ReturnWindow.M1.start(LocalDate.parse("2026-03-31"))).isEqualTo(LocalDate.parse("2026-02-28"));
        assertThat(ReturnWindow.YTD.start(LocalDate.parse("2027-01-04"))).isEqualTo(LocalDate.parse("2026-12-31"));
        assertThat(ReturnWindow.D1.start(LocalDate.parse("2027-01-01"))).isEqualTo(LocalDate.parse("2026-12-31"));
    }

    @Test
    void benchmarkEntityCarriesTheUi2Q8Note() {
        EntitySeries entity = EntitySeries.benchmark(ComparableRef.parse("BENCHMARK:bist100"));

        assertThat(entity.label()).isEqualTo("BIST100");
        assertThat(entity.currency()).isNull();
        assertThat(entity.series()).isNull();
        assertThat(entity.forcedStatus()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(entity.notes())
                .containsExactly("BENCHMARK:BIST100: no benchmark series has an approved source (UI2-Q8)");
        assertThatThrownBy(() -> EntitySeries.benchmark(ComparableRef.ALL))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

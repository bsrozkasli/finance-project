package com.ozkaslibasar.financeproject.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionSource;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.CompositionResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.MonthlyReturnsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioLedgerLockPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class PortfolioAnalyticsCalculatorSeriesTest {

    private static final Instant NOW = Instant.parse("2026-10-30T12:00:00Z");
    private static final Instant OBSERVED = Instant.parse("2026-10-29T21:00:00Z");

    private final PortfolioLedgerService ledger =
            new PortfolioLedgerService(mock(PortfolioTransactionPort.class), mock(PortfolioLedgerLockPort.class));
    private final PortfolioAnalyticsCalculator calculator = new PortfolioAnalyticsCalculator(ledger);

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static LocalDate d(String iso) {
        return LocalDate.parse(iso);
    }

    private static long idSeq = 1;

    private static PortfolioTransaction tx(PortfolioTransactionAction action, String symbol, String qty, String price,
                                           String fee, String date) {
        return new PortfolioTransaction(idSeq++, 1L, "default", symbol, PortfolioAssetType.US_STOCK, action,
                bd(qty), bd(price), "USD", bd(fee), BigDecimal.ONE, d(date), PortfolioTransactionSource.MANUAL,
                null, null, null);
    }

    private static PortfolioTransaction buy(String symbol, String qty, String price, String date) {
        return tx(PortfolioTransactionAction.BUY, symbol, qty, price, "0", date);
    }

    private static PriceSeries series(String symbol, String currency, String... dateClosePairs) {
        TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
        for (int i = 0; i < dateClosePairs.length; i += 2) {
            closes.put(d(dateClosePairs[i]), bd(dateClosePairs[i + 1]));
        }
        return new PriceSeries(symbol, currency, closes, OBSERVED);
    }

    private static PriceSeries usd(String symbol, String... dateClosePairs) {
        return series(symbol, "USD", dateClosePairs);
    }

    private static List<BigDecimal> money(String... values) {
        return Arrays.stream(values).map(v -> v == null ? null : bd(v).setScale(4)).toList();
    }

    private MonthlyReturnsResult monthly(List<PortfolioTransaction> txs, Map<String, PriceSeries> series, int months) {
        return calculator.monthlyReturns("USD", txs, series, months, NOW);
    }

    private static List<BigDecimal> values(CompositionResult result, String key) {
        return result.series().stream().filter(s -> s.key().equals(key)).findFirst().orElseThrow().values();
    }

    // ---------------------------------------------------------------- monthly returns

    @Test
    void singleBuyThenPriceMovesGivesPriceReturnPerMonth() {
        // 10 sh bought 09-01 @100 (inflow 1000 at start of day, V=1000 -> r=0).
        // 09-30 close 110: V=1100, r=(1100-1000)/1000=0.1  => Sept 0.100000
        // 10-15 close 99:  V=990,  r=(990-1100)/1100=-0.1  => Oct -0.100000
        MonthlyReturnsResult result = monthly(List.of(buy("AAPL", "10", "100", "2026-09-01")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "100", "2026-09-30", "110", "2026-10-15", "99")), 2);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.currency()).isEqualTo("USD");
        assertThat(result.asOf()).isEqualTo(OBSERVED);
        assertThat(result.items()).containsExactly(
                new MonthlyReturnsResult.Item("2026-09", bd("0.100000")),
                new MonthlyReturnsResult.Item("2026-10", bd("-0.100000")));
        assertThat(result.positiveMonths()).isEqualTo(1);
        assertThat(result.best()).isEqualTo(new MonthlyReturnsResult.MonthValue("2026-09", bd("0.100000")));
        assertThat(result.worst()).isEqualTo(new MonthlyReturnsResult.MonthValue("2026-10", bd("-0.100000")));
    }

    @Test
    void secondBuyMidMonthIsNotPerformance() {
        // Flat price 100. 09-01 buy 10: r=0. 09-15 buy 10 more @100: Vprev=1000, I=1000, V=2000
        // r=(2000-1000-1000)/(1000+1000)=0; 09-30 flat r=0 => Sept 0.000000
        MonthlyReturnsResult result = monthly(
                List.of(buy("AAPL", "10", "100", "2026-09-01"), buy("AAPL", "10", "100", "2026-09-15")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "100", "2026-09-15", "100", "2026-09-30", "100")), 1);

        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", bd("0.000000")));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.positiveMonths()).isZero();
    }

    @Test
    void secondBuyDilutesTheDayReturnOnlyByItsStartOfDayInflow() {
        // 09-01 buy 10 @100 (r=0). 09-15 close 110, buy 10 @110: Vprev=1000, I=1100, V=2200
        // r=(2200-1000-1100)/(1000+1100)=100/2100=0.047619 ; 09-30 flat r=0 => Sept 0.047619
        MonthlyReturnsResult result = monthly(
                List.of(buy("AAPL", "10", "100", "2026-09-01"), buy("AAPL", "10", "110", "2026-09-15")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "100", "2026-09-15", "110", "2026-09-30", "110")), 1);

        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", bd("0.047619")));
    }

    @Test
    void fullSellAbovePreviousCloseUsesEndOfDayOutflow() {
        // 09-01 buy 10 @100 (V=1000). 09-02 close 102, sell 10 @102 fee 2: V=0, O=10*102-2=1018, I=0
        // r=(0+1018-1000-0)/(1000+0)=0.018 => Sept 0.018000 (no blow-up)
        MonthlyReturnsResult result = monthly(
                List.of(buy("AAPL", "10", "100", "2026-09-01"),
                        tx(PortfolioTransactionAction.SELL, "AAPL", "10", "102", "2", "2026-09-02")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "100", "2026-09-02", "102")), 1);

        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", bd("0.018000")));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void dividendCountsAsReturn() {
        // 09-01 buy 10 @100. 09-02 flat close 100 plus dividend 20: r=(1000+20-1000)/1000=0.02
        MonthlyReturnsResult result = monthly(
                List.of(buy("AAPL", "10", "100", "2026-09-01"),
                        tx(PortfolioTransactionAction.DIVIDEND, "AAPL", "0", "20", "0", "2026-09-02")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "100", "2026-09-02", "100")), 1);

        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", bd("0.020000")));
    }

    @Test
    void standaloneFeeLowersReturn() {
        // 09-01 buy 10 @100. 09-02 flat close, FEE 5: I=5, V=1000
        // r=(1000-1000-5)/(1000+5)=-5/1005=-0.004975124 => -0.004975
        MonthlyReturnsResult result = monthly(
                List.of(buy("AAPL", "10", "100", "2026-09-01"),
                        tx(PortfolioTransactionAction.FEE, null, "0", "0", "5", "2026-09-02")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "100", "2026-09-02", "100")), 1);

        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", bd("-0.004975")));
        assertThat(result.worst().value()).isEqualByComparingTo("-0.004975");
    }

    @Test
    void monthsReturnsCompoundDailyReturns() {
        // closes 100, 110, 121 on 09-01, 09-15, 09-30: r=0, 0.1, 0.1 => 1.1*1.1-1=0.21
        MonthlyReturnsResult result = monthly(List.of(buy("AAPL", "10", "100", "2026-09-01")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "100", "2026-09-15", "110", "2026-09-30", "121")), 1);

        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", bd("0.210000")));
    }

    @Test
    void heldSymbolWithoutPriceHistoryMakesThatMonthNullAndStatusPartial() {
        // Sept: AAPL only, r=0 then 110/100-1=0.1 => 0.100000.
        // Oct: MSFT bought 10-05 has no series -> V null -> Oct null.
        MonthlyReturnsResult result = monthly(
                List.of(buy("AAPL", "10", "100", "2026-09-01"), buy("MSFT", "5", "50", "2026-10-05")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "100", "2026-09-30", "110", "2026-10-05", "110",
                        "2026-10-30", "110")), 2);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.items()).containsExactly(
                new MonthlyReturnsResult.Item("2026-09", bd("0.100000")),
                new MonthlyReturnsResult.Item("2026-10", null));
        assertThat(result.notes()).contains("MSFT: no price history");
        assertThat(result.best().month()).isEqualTo("2026-09");
    }

    @Test
    void monthsWithoutHoldingsAreNull() {
        // First buy 10-05; September held nothing -> null. Oct: 100 -> 110 = 0.1
        MonthlyReturnsResult result = monthly(List.of(buy("AAPL", "10", "100", "2026-10-05")),
                Map.of("AAPL", usd("AAPL", "2026-09-10", "90", "2026-10-05", "100", "2026-10-30", "110")), 2);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.items()).containsExactly(
                new MonthlyReturnsResult.Item("2026-09", null),
                new MonthlyReturnsResult.Item("2026-10", bd("0.100000")));
        assertThat(result.positiveMonths()).isEqualTo(1);
        assertThat(result.best()).isEqualTo(new MonthlyReturnsResult.MonthValue("2026-10", bd("0.100000")));
        assertThat(result.worst()).isEqualTo(result.best());
    }

    @Test
    void noTransactionsIsEmpty() {
        MonthlyReturnsResult result = monthly(List.of(), Map.of(), 6);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.items()).isEmpty();
        assertThat(result.asOf()).isEqualTo(NOW);
        assertThat(result.best()).isNull();
        assertThat(result.worst()).isNull();
        assertThat(result.positiveMonths()).isZero();
    }

    @Test
    void currencyMismatchLeavesAllMonthsNullAndUnavailable() {
        MonthlyReturnsResult result = monthly(List.of(buy("SAP", "10", "100", "2026-09-01")),
                Map.of("SAP", series("SAP", "EUR", "2026-09-01", "100", "2026-09-30", "110")), 1);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", null));
        assertThat(result.notes()).contains("SAP: currency EUR differs from base USD; no FX conversion");
        assertThat(result.asOf()).isEqualTo(NOW);
    }

    // ---------------------------------------------------------------- composition

    /** Weeks: 10-16 (Fri, wk42), 10-23 (Fri, wk43), 10-28 + 10-30 (wk44 -> 10-30). */
    private static final String[] DATES = {"2026-10-14", "2026-10-16", "2026-10-23", "2026-10-28", "2026-10-30"};

    private static PriceSeries on(String symbol, String... closes) {
        String[] pairs = new String[DATES.length * 2];
        for (int i = 0; i < DATES.length; i++) {
            pairs[2 * i] = DATES[i];
            pairs[2 * i + 1] = closes[i];
        }
        return usd(symbol, pairs);
    }

    private CompositionResult composition(List<PortfolioTransaction> txs, Map<String, PriceSeries> series, int top) {
        return calculator.compositionHistory("USD", txs, series, 1, top, NOW);
    }

    @Test
    void sampledWeeklyAtLastAvailableDateAndTopNWithOthersSum() {
        // A 10 sh: 10-16 close 11 -> 110, 10-23 close 12 -> 120, 10-30 close 14 -> 140
        // B  5 sh: 20 ->100, 30 -> 150, 40 -> 200 ;  C 2 sh @5 -> 10 each
        // ranking by latest value: B 200, A 140, C 10 ; top=1 => B own, OTHERS=A+C = 120, 130, 150
        Map<String, PriceSeries> series = Map.of(
                "A", on("A", "10", "11", "12", "13", "14"),
                "B", on("B", "20", "20", "30", "30", "40"),
                "C", on("C", "5", "5", "5", "5", "5"));
        CompositionResult result = composition(List.of(buy("A", "10", "10", "2026-10-01"),
                buy("B", "5", "20", "2026-10-01"), buy("C", "2", "5", "2026-10-01")), series, 1);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.asOf()).isEqualTo(OBSERVED);
        assertThat(result.dates()).containsExactly(d("2026-10-16"), d("2026-10-23"), d("2026-10-30"));
        assertThat(result.series()).extracting(CompositionResult.Series::key).containsExactly("B", "OTHERS");
        assertThat(values(result, "B")).containsExactlyElementsOf(money("100", "150", "200"));
        assertThat(values(result, "OTHERS")).containsExactlyElementsOf(money("120", "130", "150"));
    }

    @Test
    void notHeldIsZeroAndOthersAbsentWhenWithinTop() {
        // A 10 sh held from 10-01: 110, 120, 140. D 4 sh bought 10-20: 10-16 not held -> 0;
        // 10-23 close 25 -> 100 ; 10-30 close 30 -> 120. Ranking A 140 > D 120; top=5 -> no OTHERS.
        Map<String, PriceSeries> series = Map.of(
                "A", on("A", "10", "11", "12", "13", "14"),
                "D", on("D", "20", "20", "25", "28", "30"));
        CompositionResult result = composition(
                List.of(buy("A", "10", "10", "2026-10-01"), buy("D", "4", "25", "2026-10-20")), series, 5);

        assertThat(result.series()).extracting(CompositionResult.Series::key).containsExactly("A", "D");
        assertThat(values(result, "A")).containsExactlyElementsOf(money("110", "120", "140"));
        assertThat(values(result, "D")).containsExactlyElementsOf(money("0", "100", "120"));
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void heldUnpricedIsNullAndOthersIsNullWhenAMemberIsNull() {
        // D (no series) bought 10-20: 10-16 not held = 0, 10-23 / 10-30 held unpriced = null.
        Map<String, PriceSeries> series = Map.of("A", on("A", "10", "11", "12", "13", "14"));
        List<PortfolioTransaction> txs =
                List.of(buy("A", "10", "10", "2026-10-01"), buy("D", "4", "25", "2026-10-20"));

        CompositionResult own = composition(txs, series, 5);
        assertThat(values(own, "A")).containsExactlyElementsOf(money("110", "120", "140"));
        assertThat(values(own, "D")).containsExactlyElementsOf(money("0", null, null));
        assertThat(own.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(own.notes()).contains("D: no price history");

        // top=1: A is ranked first (priced), D lands in OTHERS = [0, null, null]
        CompositionResult grouped = composition(txs, series, 1);
        assertThat(grouped.series()).extracting(CompositionResult.Series::key).containsExactly("A", "OTHERS");
        assertThat(values(grouped, "OTHERS")).containsExactlyElementsOf(money("0", null, null));
    }

    @Test
    void currencyMismatchGivesNullValuesAndUnavailable() {
        Map<String, PriceSeries> series = Map.of("SAP", series("SAP", "EUR", "2026-10-16", "10", "2026-10-30", "12"));
        CompositionResult result = composition(List.of(buy("SAP", "3", "10", "2026-10-01")), series, 5);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.dates()).containsExactly(d("2026-10-16"), d("2026-10-30"));
        assertThat(values(result, "SAP")).containsExactly((BigDecimal) null, null);
        assertThat(result.notes()).contains("SAP: currency EUR differs from base USD; no FX conversion");
    }

    @Test
    void compositionWithoutTransactionsIsEmpty() {
        CompositionResult result = composition(new ArrayList<>(), Map.of(), 5);

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.dates()).isEmpty();
        assertThat(result.series()).isEmpty();
        assertThat(result.asOf()).isEqualTo(NOW);
    }

    // ---------------------------------------------------------------- fix round 1

    @Test
    void portfolioThatNeverHeldAnythingIsEmptyForMonthlyAndComposition() {
        List<PortfolioTransaction> txs =
                List.of(tx(PortfolioTransactionAction.CASH_DEPOSIT, null, "0", "0", "0", "2026-09-01"));

        MonthlyReturnsResult monthly = monthly(txs, Map.of(), 2);
        assertThat(monthly.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(monthly.items()).containsExactly(
                new MonthlyReturnsResult.Item("2026-09", null), new MonthlyReturnsResult.Item("2026-10", null));

        CompositionResult composition = composition(txs, Map.of(), 5);
        assertThat(composition.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(composition.series()).isEmpty();
    }

    @Test
    void missingCloseBeforeHeldDateIsNotedOnceWithEarliestDate() {
        // AAPL bought 09-01 but its series starts 09-10: held on 09-01 without any close.
        MonthlyReturnsResult result = monthly(List.of(buy("AAPL", "10", "100", "2026-09-01")),
                Map.of("AAPL", usd("AAPL", "2026-09-10", "100", "2026-09-30", "110")), 1);
        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", null));
        assertThat(result.notes()).containsExactly("AAPL: no close on or before 2026-09-01");

        // B bought 10-01 but only has closes from 10-23: first sample 10-16 has no close for it.
        CompositionResult composition = composition(
                List.of(buy("A", "10", "10", "2026-10-01"), buy("B", "1", "10", "2026-10-01")),
                Map.of("A", on("A", "10", "11", "12", "13", "14"),
                        "B", usd("B", "2026-10-23", "10", "2026-10-30", "12")), 5);
        assertThat(values(composition, "B")).containsExactlyElementsOf(money(null, "10", "12"));
        assertThat(composition.notes()).containsExactly("B: no close on or before 2026-10-16");
    }

    @Test
    void nonPositiveBaseDayIsNotedAndCappedAtThree() {
        // Zero closes: V=0 while held and I=0 -> denominator 0 on every day; 4 days, only 3 notes.
        MonthlyReturnsResult result = monthly(List.of(buy("AAPL", "10", "0", "2026-09-01")),
                Map.of("AAPL", usd("AAPL", "2026-09-01", "0", "2026-09-02", "0", "2026-09-03", "0",
                        "2026-09-04", "0")), 1);

        assertThat(result.items()).containsExactly(new MonthlyReturnsResult.Item("2026-09", null));
        assertThat(result.notes()).containsExactly(
                "return undefined on 2026-09-01: non-positive base",
                "return undefined on 2026-09-02: non-positive base",
                "return undefined on 2026-09-03: non-positive base");
    }

    @Test
    void othersRoundsOnceAfterSummingUnroundedMembers() {
        // X and Y each 1 sh at 10.00004 -> each rounds to 10.0000 (sum of rounded = 20.0000),
        // but 10.00004 + 10.00004 = 20.00008 -> 20.0001 when rounded once. top=0 puts both in OTHERS.
        Map<String, PriceSeries> series = Map.of(
                "X", on("X", "10.00004", "10.00004", "10.00004", "10.00004", "10.00004"),
                "Y", on("Y", "10.00004", "10.00004", "10.00004", "10.00004", "10.00004"));
        CompositionResult result = composition(
                List.of(buy("X", "1", "10", "2026-10-01"), buy("Y", "1", "10", "2026-10-01")), series, 0);

        assertThat(result.series()).extracting(CompositionResult.Series::key).containsExactly("OTHERS");
        assertThat(values(result, "OTHERS")).containsExactlyElementsOf(money("20.0001", "20.0001", "20.0001"));
    }
}

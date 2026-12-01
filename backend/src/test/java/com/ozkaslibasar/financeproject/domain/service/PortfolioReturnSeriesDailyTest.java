package com.ozkaslibasar.financeproject.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionSource;
import com.ozkaslibasar.financeproject.domain.model.analytics.DailyReturnSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioLedgerLockPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Daily time-weighted returns, driven through {@link PortfolioAnalyticsCalculator#dailyReturns}. */
class PortfolioReturnSeriesDailyTest {

    private static final Instant NOW = Instant.parse("2026-10-30T12:00:00Z");
    private static final Instant OBSERVED = Instant.parse("2026-10-29T21:00:00Z");
    private static final String BASE = "TRY";

    private static final LocalDate D0 = LocalDate.parse("2026-09-01");
    private static final LocalDate D1 = LocalDate.parse("2026-09-02");
    private static final LocalDate D2 = LocalDate.parse("2026-09-03");
    private static final LocalDate D3 = LocalDate.parse("2026-09-04");

    private final PortfolioLedgerService ledger =
            new PortfolioLedgerService(mock(PortfolioTransactionPort.class), mock(PortfolioLedgerLockPort.class));
    private final PortfolioAnalyticsCalculator calculator = new PortfolioAnalyticsCalculator(ledger);

    private static long idSeq = 1;

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static LocalDate d(String iso) {
        return LocalDate.parse(iso);
    }

    private static PortfolioTransaction tx(PortfolioTransactionAction action, String symbol, String qty, String price,
                                           String fee, LocalDate date) {
        return new PortfolioTransaction(idSeq++, 1L, "default", symbol, PortfolioAssetType.BIST_STOCK, action,
                bd(qty), bd(price), BASE, bd(fee), BigDecimal.ONE, date, PortfolioTransactionSource.MANUAL,
                null, null, null);
    }

    private static PortfolioTransaction buy(String symbol, String qty, String price, LocalDate date) {
        return tx(PortfolioTransactionAction.BUY, symbol, qty, price, "0", date);
    }

    private static PortfolioTransaction sell(String symbol, String qty, String price, LocalDate date) {
        return tx(PortfolioTransactionAction.SELL, symbol, qty, price, "0", date);
    }

    private static PriceSeries series(String symbol, String currency, String... dateClosePairs) {
        TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
        for (int i = 0; i < dateClosePairs.length; i += 2) {
            closes.put(d(dateClosePairs[i]), bd(dateClosePairs[i + 1]));
        }
        return new PriceSeries(symbol, currency, closes, OBSERVED);
    }

    private static PriceSeries tryClosesD1toD3(String symbol, String c1, String c2, String c3) {
        return series(symbol, BASE, D1.toString(), c1, D2.toString(), c2, D3.toString(), c3);
    }

    private DailyReturnSeries daily(List<PortfolioTransaction> txs, Map<String, PriceSeries> series, LocalDate from) {
        return calculator.dailyReturns(BASE, txs, series, from, NOW);
    }

    private static void assertReturn(DailyReturnSeries result, LocalDate date, String expected) {
        assertThat(result.returns()).containsKey(date);
        assertThat(result.returns().get(date)).as("return on %s", date).isEqualByComparingTo(expected);
    }

    // ---------------------------------------------------------------- the daily time-weighted return

    @Test
    void buyThenPriceMovesGivesOneReturnPerHeldDate() {
        // 10 sh bought D1 @100 (inflow 1000 at start of day, V=1000 -> r=0).
        // D2 close 110: r=(1100-1000)/1000=0.10 ; D3 close 99: r=(990-1100)/1100=-0.10
        DailyReturnSeries result = daily(List.of(buy("HS1", "10", "100", D1)),
                Map.of("HS1", tryClosesD1toD3("HS1", "100", "110", "99")), D0);

        assertThat(result.heldEver()).isTrue();
        assertThat(result.firstHeldDate()).isEqualTo(D1);
        assertThat(result.returns().keySet()).containsExactly(D1, D2, D3);
        assertReturn(result, D1, "0");
        assertReturn(result, D2, "0.10");
        assertReturn(result, D3, "-0.10");
        assertThat(result.asOf()).isEqualTo(OBSERVED);
        assertThat(result.notes()).isEmpty();
    }

    @Test
    void secondBuyIsAFlowNotPerformance() {
        // As above, plus 10 sh bought D2 @110 (inflow 1100 at start of day):
        // D2: Vprev=1000, I=1100, V=2200 -> r=(2200-1000-1100)/(1000+1100)=100/2100
        // D3: close 99, V=1980 -> r=(1980-2200)/2200=-0.10
        DailyReturnSeries result = daily(
                List.of(buy("HS1", "10", "100", D1), buy("HS1", "10", "110", D2)),
                Map.of("HS1", tryClosesD1toD3("HS1", "100", "110", "99")), D0);

        assertThat(result.returns().keySet()).containsExactly(D1, D2, D3);
        assertReturn(result, D1, "0");
        assertThat(result.returns().get(D2))
                .isEqualByComparingTo(bd("100").divide(bd("2100"), new MathContext(24, RoundingMode.HALF_UP)));
        assertThat(result.returns().get(D2).setScale(6, RoundingMode.HALF_UP)).isEqualByComparingTo("0.047619");
        assertReturn(result, D3, "-0.10");
    }

    @Test
    void returnsHoldOnlyDatesStrictlyAfterFromButFirstHeldDateIgnoresIt() {
        DailyReturnSeries result = daily(List.of(buy("HS1", "10", "100", D1)),
                Map.of("HS1", tryClosesD1toD3("HS1", "100", "110", "99")), D2);

        assertThat(result.returns().keySet()).containsExactly(D3);
        assertReturn(result, D3, "-0.10");
        assertThat(result.heldEver()).isTrue();
        assertThat(result.firstHeldDate()).isEqualTo(D1);
    }

    @Test
    void fromAfterTheLastCloseGivesNoReturnsButStillReportsFirstHeldDate() {
        DailyReturnSeries result = daily(List.of(buy("HS1", "10", "100", D1)),
                Map.of("HS1", tryClosesD1toD3("HS1", "100", "110", "99")), D3);

        assertThat(result.returns()).isEmpty();
        assertThat(result.heldEver()).isTrue();
        assertThat(result.firstHeldDate()).isEqualTo(D1);
        assertThat(result.notes()).isEmpty();
    }

    @Test
    void sellEndsTheHoldingAndFlatDaysBetweenPositionsGetNoEntry() {
        // closes: 08-31, 09-01, 09-02, 09-03, 09-04, 09-07 ; buy 10 @100 on 09-01, full sell @105 on 09-02,
        // buy 10 @100 again on 09-04. 09-03 holds nothing and the previous valuation date (09-02) ended flat.
        // 09-01 r=0 ; 09-02 close 105, V=0, O=1050 -> r=(0+1050-1000)/1000=0.05 ;
        // 09-04 Vprev=0, I=1000, V=1000 -> r=0 ; 09-07 close 110 -> r=0.10
        Map<String, PriceSeries> series = Map.of("HS1", series("HS1", BASE,
                "2026-08-31", "99", "2026-09-01", "100", "2026-09-02", "105", "2026-09-03", "107",
                "2026-09-04", "100", "2026-09-07", "110"));
        DailyReturnSeries result = daily(
                List.of(buy("HS1", "10", "100", d("2026-09-01")), sell("HS1", "10", "105", d("2026-09-02")),
                        buy("HS1", "10", "100", d("2026-09-04"))),
                series, d("2026-08-01"));

        assertThat(result.returns().keySet())
                .containsExactly(d("2026-09-01"), d("2026-09-02"), d("2026-09-04"), d("2026-09-07"));
        assertThat(result.returns()).doesNotContainKey(d("2026-08-31")).doesNotContainKey(d("2026-09-03"));
        assertReturn(result, d("2026-09-01"), "0");
        assertReturn(result, d("2026-09-02"), "0.05");
        assertReturn(result, d("2026-09-04"), "0");
        assertReturn(result, d("2026-09-07"), "0.10");
        assertThat(result.firstHeldDate()).isEqualTo(d("2026-09-01"));
    }

    // ---------------------------------------------------------------- unavailable evidence

    @Test
    void heldSymbolWithEmptySeriesMapsEveryHeldDateToNullWithTheNote() {
        // HS1 has no closes; HS2 supplies the valuation dates. Any held unpriced symbol makes the day undefined.
        DailyReturnSeries result = daily(
                List.of(buy("HS1", "10", "100", D1), buy("HS2", "5", "50", D1)),
                Map.of("HS1", series("HS1", BASE),
                        "HS2", tryClosesD1toD3("HS2", "50", "55", "60")), D0);

        assertThat(result.heldEver()).isTrue();
        assertThat(result.returns().keySet()).containsExactly(D1, D2, D3);
        assertThat(result.returns().values()).containsOnlyNulls();
        assertThat(result.notes()).containsExactly("HS1: no price history");
    }

    @Test
    void soleHeldSymbolWithoutAnyCloseIsNullOnItsTradeDatesAndKeepsFirstHeldDate() {
        DailyReturnSeries emptySeries = daily(
                List.of(buy("HS1", "10", "100", D1), buy("HS1", "10", "100", D2)),
                Map.of("HS1", series("HS1", BASE)), D0);

        assertThat(emptySeries.heldEver()).isTrue();
        assertThat(emptySeries.firstHeldDate()).isEqualTo(D1);
        assertThat(emptySeries.returns().keySet()).containsExactly(D1, D2);
        assertThat(emptySeries.returns().values()).containsOnlyNulls();
        assertThat(emptySeries.notes()).containsExactly("HS1: no price history");
        assertThat(emptySeries.asOf()).isNull();

        DailyReturnSeries missingSeries = daily(List.of(buy("HS1", "10", "100", D1)), Map.of(), D0);
        assertThat(missingSeries.firstHeldDate()).isEqualTo(D1);
        assertThat(missingSeries.returns().keySet()).containsExactly(D1);
        assertThat(missingSeries.returns().get(D1)).isNull();
        assertThat(missingSeries.notes()).containsExactly("HS1: no price history");
    }

    @Test
    void buyAfterTheLastCloseIsHeldEverButHasNoReturns() {
        // The newest close (D2) predates the buy (D3): nothing is valued, yet the portfolio was held from D3.
        DailyReturnSeries result = daily(List.of(buy("HS1", "10", "100", D3)),
                Map.of("HS1", series("HS1", BASE, D1.toString(), "100", D2.toString(), "101")), D0);

        assertThat(result.heldEver()).isTrue();
        assertThat(result.firstHeldDate()).isEqualTo(D3);
        assertThat(result.returns()).isEmpty();
    }

    @Test
    void currencyMismatchMakesEveryHeldDateNullWithTheFxNote() {
        DailyReturnSeries result = daily(List.of(buy("HS1", "10", "100", D1)),
                Map.of("HS1", series("HS1", "USD", D1.toString(), "100", D2.toString(), "110")), D0);

        assertThat(result.returns().keySet()).containsExactly(D1, D2);
        assertThat(result.returns().values()).containsOnlyNulls();
        assertThat(result.notes()).containsExactly("HS1: currency USD differs from base TRY; no FX conversion");
        // Every bought symbol has closes, but none in the base currency: there is no priced observation, so the
        // series is not as fresh as the clock.
        assertThat(result.asOf()).isNull();
    }

    @Test
    void aForeignCurrencySeriesNeverMakesTheAsOfFresher() {
        // HS1 (base currency) was last observed on OBSERVED; HS2 (USD) was observed later but is not priced.
        Instant later = Instant.parse("2026-10-30T11:00:00Z");
        PriceSeries foreign = new PriceSeries("HS2", "USD", new TreeMap<>(Map.of(D1, bd("50"), D2, bd("55"))), later);

        DailyReturnSeries result = daily(
                List.of(buy("HS1", "10", "100", D1), buy("HS2", "5", "50", D1)),
                Map.of("HS1", tryClosesD1toD3("HS1", "100", "110", "99"), "HS2", foreign), D0);

        assertThat(result.asOf()).isEqualTo(OBSERVED);
    }

    @Test
    void missingCloseNoteCoversOnlyReturnedDates() {
        // Bought 09-01 but the series starts 09-10: the held 09-01 has no close.
        List<PortfolioTransaction> txs = List.of(buy("HS1", "10", "100", D0));
        Map<String, PriceSeries> series =
                Map.of("HS1", series("HS1", BASE, "2026-09-10", "100", "2026-09-30", "110"));

        DailyReturnSeries withFirstDay = daily(txs, series, d("2026-08-31"));
        assertThat(withFirstDay.returns().keySet()).containsExactly(D0, d("2026-09-10"), d("2026-09-30"));
        assertThat(withFirstDay.returns().get(D0)).isNull();
        assertThat(withFirstDay.returns().get(d("2026-09-10"))).isNull();
        assertReturn(withFirstDay, d("2026-09-30"), "0.10");
        assertThat(withFirstDay.notes()).containsExactly("HS1: no close on or before 2026-09-01");

        DailyReturnSeries afterFirstDay = daily(txs, series, D0);
        assertThat(afterFirstDay.returns().keySet()).containsExactly(d("2026-09-10"), d("2026-09-30"));
        assertThat(afterFirstDay.notes()).isEmpty();
        assertThat(afterFirstDay.firstHeldDate()).isEqualTo(D0);
    }

    @Test
    void nonPositiveBaseDayIsNullWithoutANote() {
        // Zero closes: V=0 while held and I=0 -> the denominator is 0, so the return is undefined.
        DailyReturnSeries result = daily(List.of(buy("HS1", "10", "0", D1)),
                Map.of("HS1", tryClosesD1toD3("HS1", "0", "0", "0")), D0);

        assertThat(result.returns().keySet()).containsExactly(D1, D2, D3);
        assertThat(result.returns().values()).containsOnlyNulls();
        assertThat(result.notes()).isEmpty();
    }

    // ---------------------------------------------------------------- nothing held

    @Test
    void neverHeldIsEmptyWithoutFirstHeldDate() {
        DailyReturnSeries result = daily(
                List.of(tx(PortfolioTransactionAction.FEE, null, "0", "0", "5", D1)), Map.of(), D0);

        assertThat(result.heldEver()).isFalse();
        assertThat(result.firstHeldDate()).isNull();
        assertThat(result.returns()).isEmpty();
        assertThat(result.notes()).isEmpty();
        assertThat(result.asOf()).isNull();
    }

    @Test
    void voidedTransactionsAreIgnored() {
        PortfolioTransaction live = buy("HS1", "10", "100", D1);
        PortfolioTransaction voided = new PortfolioTransaction(live.id(), live.portfolioId(), live.userId(),
                live.symbol(), live.assetType(), live.action(), live.quantity(), live.price(), live.currency(),
                live.fee(), live.fxRateToBase(), live.tradeDate(), live.source(), null, null, null,
                live.originLocator(), Instant.parse("2026-09-05T00:00:00Z"));

        DailyReturnSeries result = daily(List.of(voided),
                Map.of("HS1", tryClosesD1toD3("HS1", "100", "110", "99")), D0);

        assertThat(result.heldEver()).isFalse();
        assertThat(result.firstHeldDate()).isNull();
        assertThat(result.returns()).isEmpty();
    }

    @Test
    void noTransactionsIsNeverHeld() {
        DailyReturnSeries result = daily(List.of(), Map.of(), D0);

        assertThat(result.heldEver()).isFalse();
        assertThat(result.firstHeldDate()).isNull();
        assertThat(result.returns()).isEmpty();
        assertThat(result.asOf()).isNull();
    }
}

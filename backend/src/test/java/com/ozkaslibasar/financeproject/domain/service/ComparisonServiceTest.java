package com.ozkaslibasar.financeproject.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionAction;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransactionSource;
import com.ozkaslibasar.financeproject.domain.model.PriceHistory;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.comparison.BenchmarksResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonMetricsResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.CorrelationMatrixResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnsHeatmapResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskFreeRate;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskReturnResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.Side;
import com.ozkaslibasar.financeproject.domain.port.outbound.AssetMetadataPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioLedgerLockPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The comparison use case over mocked ports and a mocked price refresh behind the real snapshot reader, ledger and
 * calculators. Expected values are worked by hand from the domain semantics, not read back from the code under test.
 *
 * <p>Calendar used below: 2026-11-20 is a Friday, 2026-11-27 the following Friday and 2026-11-28 a Saturday.
 */
class ComparisonServiceTest {

    private static final String USER = "default";
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final Instant OBSERVED = Instant.parse("2026-11-27T21:00:00Z");

    private static final String BETA_NOTE = "beta needs a BIST 100 series, which has no approved source (UI2-Q8)";
    private static final String MIXED_ALL_NOTE = "portfolios use different base currencies; no FX conversion";
    private static final String MIXED_ENTITIES_NOTE =
            "entities use different base currencies; each return is in its own currency";
    private static final String AAA_SEVERAL_CURRENCIES_NOTE =
            "AAA: recorded in several currencies (TRY, USD); no FX conversion";
    private static final String NO_TRY_RATE_NOTE = "no risk-free rate configured for TRY; Sharpe is null";
    private static final String BIST_NOTE = "BENCHMARK:BIST100: no benchmark series has an approved source (UI2-Q8)";

    private final PortfolioPort portfolioPort = mock(PortfolioPort.class);
    private final PortfolioTransactionPort transactionPort = mock(PortfolioTransactionPort.class);
    private final AssetMetadataPort metadataPort = mock(AssetMetadataPort.class);
    private final PriceRefreshService priceRefresh = mock(PriceRefreshService.class);
    private final List<Portfolio> portfolios = new ArrayList<>();
    private final Map<Long, List<PortfolioTransaction>> txs = new HashMap<>();
    private ComparisonService service;
    private PortfolioSnapshotReader reader;
    private PortfolioAnalyticsCalculator analytics;

    @BeforeEach
    void setUp() {
        PortfolioLedgerService ledger =
                new PortfolioLedgerService(mock(PortfolioTransactionPort.class), mock(PortfolioLedgerLockPort.class));
        analytics = new PortfolioAnalyticsCalculator(ledger);
        reader = new PortfolioSnapshotReader(transactionPort, metadataPort, priceRefresh, ledger, analytics);
        service = serviceWith(Map.of());
        when(portfolioPort.findByUserId(USER)).thenReturn(portfolios);
        when(portfolioPort.findByIdAndUserId(99L, USER)).thenReturn(Optional.empty());
        when(transactionPort.findByPortfolioIdAndUserId(anyLong(), anyString())).thenReturn(List.of());
    }

    private ComparisonService serviceWith(Map<String, RiskFreeRate> riskFree) {
        return new ComparisonService(portfolioPort, transactionPort, reader, analytics, new ComparisonCalculator(),
                riskFree, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ---------------------------------------------------------------- helpers

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private void portfolio(long id, String currency) {
        Portfolio p = new Portfolio(id, USER, "P" + id, currency, null, false, null, null);
        when(portfolioPort.findByIdAndUserId(id, USER)).thenReturn(Optional.of(p));
        portfolios.add(p);
    }

    private void trade(long portfolioId, PortfolioTransactionAction action, String symbol, String qty, String price,
                       String currency, String date) {
        PortfolioTransaction t = new PortfolioTransaction(null, portfolioId, USER, symbol, PortfolioAssetType.US_STOCK,
                action, bd(qty), bd(price), currency, BigDecimal.ZERO, BigDecimal.ONE, LocalDate.parse(date),
                PortfolioTransactionSource.MANUAL, null, null, null);
        List<PortfolioTransaction> list = txs.computeIfAbsent(portfolioId, k -> new ArrayList<>());
        list.add(t);
        when(transactionPort.findByPortfolioIdAndUserId(portfolioId, USER)).thenReturn(list);
    }

    private void buy(long portfolioId, String symbol, String qty, String price, String date) {
        trade(portfolioId, PortfolioTransactionAction.BUY, symbol, qty, price, "TRY", date);
    }

    private void sell(long portfolioId, String symbol, String qty, String price, String date) {
        trade(portfolioId, PortfolioTransactionAction.SELL, symbol, qty, price, "TRY", date);
    }

    private static List<PriceHistory> rows(String symbol, String... dateClose) {
        List<PriceHistory> rows = new ArrayList<>();
        for (int i = 0; i < dateClose.length; i += 2) {
            BigDecimal c = bd(dateClose[i + 1]);
            rows.add(new PriceHistory(symbol, c, c, c, c, BigDecimal.ONE,
                    LocalDateTime.parse(dateClose[i] + "T21:00:00")));
        }
        return rows;
    }

    /** Daily closes ({@code date, close} pairs) of one symbol, whatever range is requested. */
    private void history(String symbol, String... dateClose) {
        when(priceRefresh.getFreshHistory(eq(symbol), eq("1d"), anyString())).thenReturn(rows(symbol, dateClose));
    }

    /** One close for every calendar day from 2026-10-20 to 2026-11-27, alternating 100 and 110 (even index first). */
    private void alternatingHistory(String symbol) {
        List<String> dateClose = new ArrayList<>();
        LocalDate day = LocalDate.parse("2026-10-20");
        for (int i = 0; !day.isAfter(LocalDate.parse("2026-11-27")); i++) {
            dateClose.add(day.toString());
            dateClose.add(i % 2 == 0 ? "100" : "110");
            day = day.plusDays(1);
        }
        history(symbol, dateClose.toArray(String[]::new));
    }

    private static void assertCell(BigDecimal actual, String expected) {
        if (expected == null) {
            assertThat(actual).isNull();
        } else {
            assertThat(actual).isNotNull();
            assertThat(actual).isEqualByComparingTo(expected);
        }
    }

    // ------------------------------------------------------- parameter errors

    @Test
    void parameterErrorsAreThrownBeforeAnyPortCall() {
        assertThatThrownBy(() -> service.metrics("nope", "ALL", "1Y"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid ref nope");
        assertThatThrownBy(() -> service.metrics("ALL", "PORTFOLIO:0", "1Y"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid ref PORTFOLIO:0");
        assertThatThrownBy(() -> service.metrics("ALL", "PORTFOLIO:1", "2Y"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid period 2Y");
        assertThatThrownBy(() -> service.correlationMatrix(null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("refs must contain 1 to 10 entries");
        assertThatThrownBy(() -> service.correlationMatrix(" "))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("refs must contain 1 to 10 entries");
        assertThatThrownBy(() -> service.correlationMatrix("ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL,ALL"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("refs must contain 1 to 10 entries");
        assertThatThrownBy(() -> service.correlationMatrix("ALL,bogus"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid ref bogus");
        assertThatThrownBy(() -> service.riskReturn("ALL", "5Y"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid period 5Y");
        assertThatThrownBy(() -> service.riskReturn("bogus", "1M"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid ref bogus");
        assertThatThrownBy(() -> service.heatmap("PORTFOLIO:1", "1D,2D"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid window 2D");
        assertThatThrownBy(() -> service.heatmap("PORTFOLIO:1", "1D,,1W"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid window ");
        assertThatThrownBy(() -> service.heatmap("PORTFOLIO:1", " , "))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid window ");
        assertThatThrownBy(() -> service.heatmap("", "1D"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("refs must contain 1 to 10 entries");

        verifyNoInteractions(portfolioPort, transactionPort, priceRefresh, metadataPort);
    }

    @Test
    void unknownPortfolioThrowsNoSuchElementBeforeAnyPriceFetch() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-27", "110");

        assertThatThrownBy(() -> service.heatmap("PORTFOLIO:1,PORTFOLIO:99", null))
                .isInstanceOf(NoSuchElementException.class).hasMessage("Portfolio not found: 99");
        assertThatThrownBy(() -> service.metrics("PORTFOLIO:99", "ALL", "1M"))
                .isInstanceOf(NoSuchElementException.class).hasMessage("Portfolio not found: 99");
        assertThatThrownBy(() -> service.correlationMatrix("PORTFOLIO:99"))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.riskReturn("PORTFOLIO:99", null))
                .isInstanceOf(NoSuchElementException.class);

        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    // ------------------------------------------------------------------- ALL

    /**
     * AAA 100 on 11-20..11-26, 110 on 11-27; BBB 200 on 11-20..11-26, 180 on 11-27. P1 buys 10 AAA on 11-20, P2 buys
     * 10 BBB on 11-24, so the two buys are on different days. The combined book:
     * 11-24 value 1000 + 2000 = 3000, start-of-day inflow 2000, previous value 1000 gives (3000 - 1000 - 2000) / 3000 = 0;
     * 11-27 value 1100 + 1800 = 2900 against 3000 gives -100 / 3000 = -0.033333. P1 alone is +0.1 and P2 alone -0.1,
     * so a mean of the two (0) or a sum of the two returns (0) cannot reproduce the combined book.
     */
    @Test
    void allConcatenatesTheTransactionsOfEveryPortfolio() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        buy(2L, "BBB", "10", "200", "2026-11-24");
        history("AAA", "2026-11-20", "100", "2026-11-23", "100", "2026-11-24", "100", "2026-11-25", "100",
                "2026-11-26", "100", "2026-11-27", "110");
        history("BBB", "2026-11-20", "200", "2026-11-23", "200", "2026-11-24", "200", "2026-11-25", "200",
                "2026-11-26", "200", "2026-11-27", "180");

        ReturnsHeatmapResult result = service.heatmap("ALL,PORTFOLIO:1,PORTFOLIO:2", "1D,1W");

        assertThat(result.windows()).containsExactly("1D", "1W");
        assertThat(result.rows()).extracting(ReturnsHeatmapResult.Row::ref)
                .containsExactly("ALL", "PORTFOLIO:1", "PORTFOLIO:2");
        assertThat(result.rows()).extracting(ReturnsHeatmapResult.Row::label)
                .containsExactly("Toplam portföy", "P1", "P2");
        ReturnsHeatmapResult.Row all = result.rows().get(0);
        assertCell(all.values().get(0), "-0.033333");
        assertCell(all.values().get(1), "-0.033333");
        ReturnsHeatmapResult.Row first = result.rows().get(1);
        assertCell(first.values().get(0), "0.100000");
        assertCell(first.values().get(1), "0.100000");
        ReturnsHeatmapResult.Row second = result.rows().get(2);
        assertCell(second.values().get(0), "-0.100000");
        assertCell(second.values().get(1), null);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(OBSERVED);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.notes()).contains("PORTFOLIO:2: history shorter than 1W");
        verify(portfolioPort).findByUserId(USER);
    }

    @Test
    void allWithDifferentBaseCurrenciesIsUnavailableWithoutLoadingAnything() {
        portfolio(1L, "TRY");
        portfolio(2L, "USD");

        ReturnsHeatmapResult result = service.heatmap("ALL", "1D");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.notes()).containsExactly(MIXED_ALL_NOTE);
        assertThat(result.currency()).isNull();
        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().get(0).ref()).isEqualTo("ALL");
        assertThat(result.rows().get(0).label()).isEqualTo("Toplam portföy");
        assertThat(result.rows().get(0).values()).containsExactly((BigDecimal) null);
        assertThat(result.asOf()).isEqualTo(NOW);
        verify(transactionPort, never()).findByPortfolioIdAndUserId(anyLong(), anyString());
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    // ------------------------------------------------- ALL with a symbol in several currencies

    /**
     * The currency of a symbol is that of its first trade-like transaction, and {@code ALL} concatenates the
     * portfolios in id order, so without a rule the answer would depend on the id order. P1 and P2 record AAA in USD
     * and TRY (once each way round); both id orders give the same unavailable answer and no price is fetched.
     */
    @ParameterizedTest
    @CsvSource({"USD,TRY", "TRY,USD"})
    void allIsUnavailableWhenOneSymbolIsRecordedInSeveralCurrenciesWhateverThePortfolioIdOrder(String first,
                                                                                               String second) {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        trade(1L, PortfolioTransactionAction.BUY, "AAA", "10", "100", first, "2026-11-20");
        trade(2L, PortfolioTransactionAction.BUY, "AAA", "10", "100", second, "2026-11-23");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");

        ReturnsHeatmapResult result = service.heatmap("ALL", "1D");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.notes()).containsExactly(AAA_SEVERAL_CURRENCIES_NOTE);
        assertThat(result.currency()).isNull();
        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().get(0).ref()).isEqualTo("ALL");
        assertThat(result.rows().get(0).values()).containsExactly((BigDecimal) null);
        assertThat(result.asOf()).isEqualTo(NOW);
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @CsvSource({"BUY,10,100", "SELL,1,100", "DIVIDEND,0,5"})
    void everyTradeLikeActionCountsTowardTheCurrenciesOfASymbol(String action, String quantity, String price) {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        trade(2L, PortfolioTransactionAction.valueOf(action), "AAA", quantity, price, "USD", "2026-11-23");

        ComparisonMetricsResult result = service.metrics("ALL", "ALL", "1M");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.notes()).contains(AAA_SEVERAL_CURRENCIES_NOTE);
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    /** Two symbols, the second recorded in three currencies: one note each, symbols and currencies sorted. */
    @Test
    void severalCurrencyNotesListSymbolsAlphabeticallyAndCurrenciesSortedAndDeduplicated() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        trade(1L, PortfolioTransactionAction.BUY, "BBB", "10", "100", "USD", "2026-11-20");
        trade(1L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "USD", "2026-11-20");
        trade(2L, PortfolioTransactionAction.BUY, "BBB", "10", "100", "TRY", "2026-11-23");
        trade(2L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "TRY", "2026-11-23");
        trade(2L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "EUR", "2026-11-24");
        trade(2L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "USD", "2026-11-25");

        ReturnsHeatmapResult result = service.heatmap("ALL", "1D");

        assertThat(result.notes()).containsExactly(
                "AAA: recorded in several currencies (EUR, TRY, USD); no FX conversion",
                "BBB: recorded in several currencies (TRY, USD); no FX conversion");
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    /** One portfolio is enough: the rule is about the transactions of every portfolio, not about a pair of them. */
    @Test
    void aSingleTradingPortfolioRecordingASymbolInTwoCurrenciesMakesAllUnavailable() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        trade(1L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "USD", "2026-11-23");

        ReturnsHeatmapResult result = service.heatmap("ALL", "1D");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.notes()).containsExactly(AAA_SEVERAL_CURRENCIES_NOTE);
    }

    /**
     * S1's rule stays per portfolio: P1 (USD) is unpriced against its TRY base, P2 (TRY) is priced, and neither
     * gets the {@code ALL} note, which only the {@code ALL} entity carries.
     */
    @Test
    void thePerPortfolioRuleIsUnchangedForASymbolRecordedInOneCurrencyPerPortfolio() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        trade(1L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "USD", "2026-11-23");
        trade(2L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "TRY", "2026-11-23");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1,PORTFOLIO:2,ALL", "1D");

        assertCell(result.rows().get(0).values().get(0), null);
        assertCell(result.rows().get(1).values().get(0), "0.100000");
        assertCell(result.rows().get(2).values().get(0), null);
        assertThat(result.notes()).contains(AAA_SEVERAL_CURRENCIES_NOTE,
                "PORTFOLIO:1: AAA: currency USD differs from base TRY; no FX conversion");
        assertThat(result.notes()).doesNotContain("PORTFOLIO:2: " + AAA_SEVERAL_CURRENCIES_NOTE);
        // ALL loads no price, P1 and P2 share the one AAA fetch.
        verify(priceRefresh, times(1)).getFreshHistory(anyString(), anyString(), anyString());
    }

    /**
     * Not conflicts: a currency spelt in another case (the transaction record upper-cases it, the service compares
     * case-insensitively all the same), and a FEE that names the symbol in another currency (not trade-like).
     */
    @Test
    void sameCurrencyInAnotherCaseAndANonTradeLikeActionAreNoConflict() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        trade(1L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "try", "2026-11-20");
        trade(2L, PortfolioTransactionAction.BUY, "AAA", "5", "100", "TRY", "2026-11-23");
        trade(2L, PortfolioTransactionAction.FEE, "AAA", "0", "0", "USD", "2026-11-24");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");

        ReturnsHeatmapResult result = service.heatmap("ALL", "1D");

        assertCell(result.rows().get(0).values().get(0), "0.100000");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.notes()).isEmpty();
    }

    @Test
    void allWithoutPortfoliosIsEmptyWithoutNotes() {
        ReturnsHeatmapResult result = service.heatmap("ALL", "1D,1W");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.notes()).isEmpty();
        assertThat(result.currency()).isNull();
        assertThat(result.rows().get(0).values()).containsExactly(null, null);
        verify(priceRefresh, never()).getFreshHistory(anyString(), anyString(), anyString());
    }

    @Test
    void portfolioThatNeverHeldAnythingIsEmptyAndKeepsItsCurrency() {
        portfolio(1L, "TRY");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1", "1D");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.notes()).isEmpty();
        assertThat(result.rows().get(0).label()).isEqualTo("P1");
        assertThat(result.rows().get(0).values()).containsExactly((BigDecimal) null);
    }

    /**
     * Review focus: P1 holds 10 HS1 from 11-23 and sells all of them on 11-25 (D3) while P2 buys 5 HS1 on D3, with
     * closes 100, 100, 120. The combined book on D3 is a start-of-day inflow of 5 x 120 = 600, an end-of-day outflow of
     * 10 x 120 = 1200, a previous value of 10 x 100 = 1000 and an ending value of 5 x 120 = 600:
     * (600 + 1200 - 1000 - 600) / (1000 + 600) = 200 / 1600 = 0.125. P1 alone is (0 + 1200 - 1000) / 1000 = 0.2.
     */
    @Test
    void allStaysDefinedWhenOnePortfolioSellsEverythingWhileAnotherBuysTheSameSymbol() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "HS1", "10", "100", "2026-11-23");
        sell(1L, "HS1", "10", "120", "2026-11-25");
        buy(2L, "HS1", "5", "120", "2026-11-25");
        history("HS1", "2026-11-23", "100", "2026-11-24", "100", "2026-11-25", "120");

        ReturnsHeatmapResult result = service.heatmap("ALL,PORTFOLIO:1", "1D");

        assertCell(result.rows().get(0).values().get(0), "0.125000");
        assertCell(result.rows().get(1).values().get(0), "0.200000");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    // ----------------------------------------------------------------- anchor

    /**
     * P1's newest close is 11-27 (D5) and P2's is 11-26 (D4). Both windows end on D5, so the 1D window (11-26, 11-27]
     * holds P1's return of 110 / 100 - 1 = 0.1 and nothing for P2, whose own anchor would have given 0.05.
     */
    @Test
    void theAnchorIsTheNewestCloseAcrossEveryRequestedPortfolio() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-23");
        buy(2L, "BBB", "10", "200", "2026-11-23");
        history("AAA", "2026-11-23", "100", "2026-11-24", "100", "2026-11-25", "100", "2026-11-26", "100",
                "2026-11-27", "110");
        history("BBB", "2026-11-23", "200", "2026-11-24", "200", "2026-11-25", "200", "2026-11-26", "210");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1,PORTFOLIO:2", "1D");

        assertCell(result.rows().get(0).values().get(0), "0.100000");
        assertCell(result.rows().get(1).values().get(0), null);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
    }

    /**
     * P1's newest close is 11-27 (D5), P2's 11-26 (D4). Only P2 ends before the shared anchor 11-27, so only P2 is
     * noted, with both dates; its values stay as the windows give them (nothing in the 1D window, so null) and the
     * status is the one it had without the note (PARTIAL). ALL holds AAA, which closes on the anchor, so it is not
     * noted: its 1D return is (3200 - 3100) / 3100 = 0.032258 (AAA 1100, BBB 2100 held at its last close 210).
     */
    @Test
    void anEntityWhosePricesEndBeforeTheAnchorIsNotedWithBothDates() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-23");
        buy(2L, "BBB", "10", "200", "2026-11-23");
        history("AAA", "2026-11-23", "100", "2026-11-24", "100", "2026-11-25", "100", "2026-11-26", "100",
                "2026-11-27", "110");
        history("BBB", "2026-11-23", "200", "2026-11-24", "200", "2026-11-25", "200", "2026-11-26", "210");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1,PORTFOLIO:2,ALL", "1D");

        assertCell(result.rows().get(0).values().get(0), "0.100000");
        assertCell(result.rows().get(1).values().get(0), null);
        assertCell(result.rows().get(2).values().get(0), "0.032258");
        assertThat(result.notes()).containsExactly("PORTFOLIO:2: prices end on 2026-11-26, before the anchor 2026-11-27");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);

        ComparisonMetricsResult metrics = service.metrics("PORTFOLIO:1", "PORTFOLIO:2", "1M");

        assertThat(metrics.notes()).contains("PORTFOLIO:2: prices end on 2026-11-26, before the anchor 2026-11-27");
        assertThat(metrics.notes()).noneMatch(note -> note.startsWith("PORTFOLIO:1: prices end"));
    }

    /**
     * The note compares an entity with the anchor of its request: P2 alone ends on its own anchor. Entities that are
     * not computed never get it: the benchmark, and P3, none of whose symbols has any close, keep only their own notes.
     */
    @Test
    void thePricesEndNoteFollowsTheRequestAnchorAndNeverTouchesEntitiesThatAreNotComputed() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        portfolio(3L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-23");
        buy(2L, "BBB", "10", "200", "2026-11-23");
        buy(3L, "CCC", "10", "50", "2026-11-23");
        history("AAA", "2026-11-23", "100", "2026-11-26", "100", "2026-11-27", "110");
        history("BBB", "2026-11-23", "200", "2026-11-25", "200", "2026-11-26", "210");
        when(priceRefresh.getFreshHistory(eq("CCC"), eq("1d"), anyString())).thenReturn(List.of());

        ReturnsHeatmapResult alone = service.heatmap("PORTFOLIO:2", "1D");

        assertCell(alone.rows().get(0).values().get(0), "0.050000");
        assertThat(alone.notes()).noneMatch(note -> note.contains("prices end"));

        ReturnsHeatmapResult mixed = service.heatmap("PORTFOLIO:2,PORTFOLIO:3,BENCHMARK:BIST100,PORTFOLIO:1", "1D");

        assertThat(mixed.notes()).contains("PORTFOLIO:2: prices end on 2026-11-26, before the anchor 2026-11-27",
                "PORTFOLIO:3: CCC: no price history", BIST_NOTE);
        assertThat(mixed.notes()).filteredOn(note -> note.contains("prices end")).hasSize(1);
    }

    /**
     * Review focus: a buy on Saturday 11-28 is after the last close (Friday 11-27) and does not move the anchor:
     * the 1D window still holds 11-27, where 10 AAA go from 100 to 110 (0.1). With a Saturday anchor it would be empty.
     */
    @Test
    void aTradeAfterTheLastCloseDoesNotMoveTheAnchor() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        buy(1L, "AAA", "5", "110", "2026-11-28");
        history("AAA", "2026-11-20", "100", "2026-11-23", "100", "2026-11-24", "100", "2026-11-25", "100",
                "2026-11-26", "100", "2026-11-27", "110");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1", "1D");

        assertCell(result.rows().get(0).values().get(0), "0.100000");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    // ------------------------------------------------------------------ asOf

    /**
     * P1 buys AAA recorded in USD, so against its TRY base it has closes but no priced observation; P2 buys BBB in
     * TRY, observed on 11-27 21:00Z. The newest observation of the answer is P2's, not the clock reading of the
     * request (11-30 12:00Z), which an entity without a priced observation must not stand in for.
     */
    @Test
    void asOfIgnoresAnEntityWhoseSymbolsAreAllInAnotherCurrencyThanItsBase() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        trade(1L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "USD", "2026-11-20");
        buy(2L, "BBB", "10", "200", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");
        history("BBB", "2026-11-20", "200", "2026-11-26", "200", "2026-11-27", "210");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1,PORTFOLIO:2", "1D");

        assertThat(result.asOf()).isEqualTo(OBSERVED);
        assertCell(result.rows().get(0).values().get(0), null);
        assertCell(result.rows().get(1).values().get(0), "0.050000");
    }

    @Test
    void asOfIsTheRequestTimeWhenNoComputedEntityHasAPricedObservation() {
        portfolio(1L, "TRY");
        trade(1L, PortfolioTransactionAction.BUY, "AAA", "10", "100", "USD", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1", "1D");

        assertThat(result.asOf()).isEqualTo(NOW);
        assertCell(result.rows().get(0).values().get(0), null);
    }

    // ------------------------------------------------------------- price loads

    @Test
    void eachSymbolIsFetchedOncePerRequestEvenWhenSeveralRefsHoldIt() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        buy(2L, "AAA", "4", "100", "2026-11-23");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1,PORTFOLIO:2,ALL", "1D");

        assertThat(result.rows()).hasSize(3);
        verify(priceRefresh, times(1)).getFreshHistory("AAA", "1d", "3mo");
        verify(priceRefresh, times(1)).getFreshHistory(anyString(), anyString(), anyString());
        verify(transactionPort, times(1)).findByPortfolioIdAndUserId(1L, USER);
        verify(transactionPort, times(1)).findByPortfolioIdAndUserId(2L, USER);
    }

    @Test
    void aRepeatedRefIsComputedOnceAndReusedInOrder() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1,PORTFOLIO:1", "1D");

        assertThat(result.rows()).hasSize(2);
        assertCell(result.rows().get(0).values().get(0), "0.100000");
        assertCell(result.rows().get(1).values().get(0), "0.100000");
        verify(priceRefresh, times(1)).getFreshHistory(anyString(), anyString(), anyString());
        verify(transactionPort, times(1)).findByPortfolioIdAndUserId(1L, USER);
    }

    /**
     * CCC is bought on 11-26 and its provider call throws. AAA still prices the book to 11-27, but while CCC is held the
     * book has no value, so the returns of 11-26 and 11-27 are undefined and nothing escapes as an exception.
     */
    @Test
    void aSymbolWhoseFetchThrowsIsUnpricedAndItsDaysAreUndefined() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        buy(1L, "CCC", "10", "50", "2026-11-26");
        history("AAA", "2026-11-20", "100", "2026-11-23", "100", "2026-11-24", "100", "2026-11-25", "100",
                "2026-11-26", "100", "2026-11-27", "110");
        when(priceRefresh.getFreshHistory(eq("CCC"), eq("1d"), anyString()))
                .thenThrow(new RuntimeException("provider down"));

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1", "1D,1W");

        assertCell(result.rows().get(0).values().get(0), null);
        assertCell(result.rows().get(0).values().get(1), null);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.notes()).contains(
                "PORTFOLIO:1: 1 daily return(s) undefined in the 1D window",
                "PORTFOLIO:1: 2 daily return(s) undefined in the 1W window",
                "PORTFOLIO:1: CCC: no price history");
    }

    @Test
    void whenNoHeldSymbolHasAnyCloseTheEntityIsUnavailableWithItsUnpricedNotes() {
        portfolio(1L, "TRY");
        buy(1L, "CCC", "10", "50", "2026-11-20");
        when(priceRefresh.getFreshHistory(eq("CCC"), eq("1d"), anyString()))
                .thenThrow(new RuntimeException("provider down"));

        ComparisonMetricsResult result = service.metrics("PORTFOLIO:1", "PORTFOLIO:1", "1M");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.a().ref()).isEqualTo("PORTFOLIO:1");
        assertCell(result.a().periodReturn(), null);
        assertCell(result.a().volatility(), null);
        assertThat(result.notes()).contains("PORTFOLIO:1: CCC: no price history");
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.asOf()).isEqualTo(NOW);
    }

    @Test
    void anEntityWithoutAnyCloseIsUnavailableEvenWhenAnotherEntityHasAnAnchor() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        buy(2L, "CCC", "10", "50", "2026-10-01");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");
        when(priceRefresh.getFreshHistory(eq("CCC"), eq("1d"), anyString())).thenReturn(List.of());

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1,PORTFOLIO:2", "1D");

        assertCell(result.rows().get(0).values().get(0), "0.100000");
        assertCell(result.rows().get(1).values().get(0), null);
        assertThat(result.notes()).contains("PORTFOLIO:2: CCC: no price history");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
    }

    @ParameterizedTest
    @CsvSource({"1M,3mo", "3M,6mo", "6M,1y", "1Y,2y"})
    void metricsLoadsTheRangeCoveringThePeriodPlusOneMonth(String period, String range) {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-27", "110");

        service.metrics("PORTFOLIO:1", "ALL", period);

        verify(priceRefresh, times(1)).getFreshHistory("AAA", "1d", range);
        verify(priceRefresh, times(1)).getFreshHistory(anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @CsvSource({"1M,3mo", "3M,6mo", "6M,1y", "1Y,2y"})
    void riskReturnLoadsTheRangeCoveringThePeriodPlusOneMonth(String period, String range) {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-27", "110");

        service.riskReturn("PORTFOLIO:1,ALL", period);

        verify(priceRefresh, times(1)).getFreshHistory("AAA", "1d", range);
        verify(priceRefresh, times(1)).getFreshHistory(anyString(), anyString(), anyString());
    }

    @Test
    void aMissingOrBlankPeriodMeansOneYear() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-27", "110");

        service.metrics("PORTFOLIO:1", "ALL", null);
        service.riskReturn("PORTFOLIO:1", "  ");

        verify(priceRefresh, times(2)).getFreshHistory("AAA", "1d", "2y");
        verify(priceRefresh, times(2)).getFreshHistory(anyString(), anyString(), anyString());
    }

    @Test
    void theCorrelationMatrixLoadsTheTwoYearRange() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-27", "110");

        service.correlationMatrix("PORTFOLIO:1,ALL");

        verify(priceRefresh, times(1)).getFreshHistory("AAA", "1d", "2y");
        verify(priceRefresh, times(1)).getFreshHistory(anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1D,1W|3mo", "1M|3mo", "3M|6mo", "1D,3M|6mo", "6M|1y", "1Y|2y", "YTD|2y", "1D,1W,1M,3M,1Y|2y",
            " 1W , 6M |1y"})
    void theHeatmapLoadsTheRangeOfItsLongestWindow(String windows, String range) {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-27", "110");

        service.heatmap("PORTFOLIO:1", windows);

        verify(priceRefresh, times(1)).getFreshHistory("AAA", "1d", range);
        verify(priceRefresh, times(1)).getFreshHistory(anyString(), anyString(), anyString());
    }

    @Test
    void theHeatmapDefaultsToTheFiveStandardWindows() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-27", "110");

        ReturnsHeatmapResult byNull = service.heatmap("PORTFOLIO:1", null);
        ReturnsHeatmapResult byBlank = service.heatmap("PORTFOLIO:1", "  ");

        assertThat(byNull.windows()).containsExactly("1D", "1W", "1M", "3M", "1Y");
        assertThat(byBlank.windows()).containsExactly("1D", "1W", "1M", "3M", "1Y");
        assertThat(byNull.rows().get(0).values()).hasSize(5);
        verify(priceRefresh, times(2)).getFreshHistory("AAA", "1d", "2y");
    }

    // --------------------------------------------------------- metrics, rf, matrix

    /**
     * Closes alternate 100 (even days) and 110 (odd days) from 10-20, so the 31 returns of the 1M window (10-27, 11-27]
     * are 16 falls of 100 / 110 - 1 = -1/11 and 15 rises of 0.1. The period return is 100 / 110 - 1 = -0.090909 and
     * so is the maximum drawdown, best day 0.1, worst day -1/11, positive days 15 / 31 = 0.483871. The sample
     * variance is (15 x 0.01 + 16 / 121 - 31 x (0.0454545 / 31)^2) / 30 = 0.009405, so the volatility is
     * sqrt(0.009405) x sqrt(252) = 1.539540. With rf 0.40 the annualised return over the 31 calendar days from 10-27
     * to 11-27 is (10 / 11)^(365 / 31) - 1 = -0.674437 and Sharpe is (-0.674437 - 0.40) / 1.539540 = -0.6979. P1 and
     * P2 hold the same symbol, so their daily returns are identical and the correlation is 1.
     */
    @Test
    void metricsOfTwoPortfoliosWithAConfiguredRiskFreeRate() {
        service = serviceWith(Map.of("TRY", new RiskFreeRate(bd("0.40"), "test source")));
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-10-20");
        buy(2L, "AAA", "3", "100", "2026-10-20");
        alternatingHistory("AAA");

        ComparisonMetricsResult result = service.metrics("PORTFOLIO:1", "PORTFOLIO:2", "1M");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.riskFreeRate()).isEqualByComparingTo("0.40");
        assertThat(result.riskFreeSource()).isEqualTo("test source");
        assertThat(result.asOf()).isEqualTo(OBSERVED);
        assertThat(result.notes()).containsExactly(BETA_NOTE);
        assertCell(result.correlation(), "1.0000");
        assertThat(result.a().ref()).isEqualTo("PORTFOLIO:1");
        assertThat(result.a().label()).isEqualTo("P1");
        assertThat(result.b().ref()).isEqualTo("PORTFOLIO:2");
        for (var metrics : List.of(result.a(), result.b())) {
            assertCell(metrics.periodReturn(), "-0.090909");
            assertCell(metrics.volatility(), "1.539540");
            assertCell(metrics.sharpe(), "-0.6979");
            assertCell(metrics.maxDrawdown(), "-0.090909");
            assertCell(metrics.beta(), null);
            assertCell(metrics.bestDay(), "0.100000");
            assertCell(metrics.worstDay(), "-0.090909");
            assertCell(metrics.positiveDayRatio(), "0.483871");
        }
        assertThat(result.better().keySet()).containsExactly("periodReturn", "volatility", "sharpe", "maxDrawdown",
                "beta", "bestDay", "worstDay", "positiveDayRatio");
        assertThat(result.better().values()).containsOnly(Side.NONE);
    }

    @Test
    void withoutARiskFreeRateForTheCurrencySharpeIsNullAndNoted() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-10-20");
        buy(2L, "AAA", "3", "100", "2026-10-20");
        alternatingHistory("AAA");

        ComparisonMetricsResult result = service.metrics("PORTFOLIO:1", "PORTFOLIO:2", "1M");

        assertThat(result.riskFreeRate()).isNull();
        assertThat(result.riskFreeSource()).isNull();
        assertCell(result.a().sharpe(), null);
        assertCell(result.a().periodReturn(), "-0.090909");
        assertThat(result.notes()).contains(NO_TRY_RATE_NOTE, BETA_NOTE);
        assertThat(result.status()).isEqualTo(AnalyticsStatus.AVAILABLE);
    }

    @Test
    void aRiskFreeRateOfAnotherCurrencyIsNotUsed() {
        service = serviceWith(Map.of("USD", new RiskFreeRate(bd("0.04"), "test source")));
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-10-20");
        alternatingHistory("AAA");

        ComparisonMetricsResult result = service.metrics("PORTFOLIO:1", "PORTFOLIO:1", "1M");

        assertThat(result.riskFreeRate()).isNull();
        assertThat(result.notes()).contains(NO_TRY_RATE_NOTE);
    }

    /** A never-held portfolio has no data but still has a currency, so the configured rate still applies. */
    @Test
    void theRiskFreeRateFollowsTheCurrencyEvenWhenNothingWasHeld() {
        service = serviceWith(Map.of("TRY", new RiskFreeRate(bd("0.40"), "test source")));
        portfolio(1L, "TRY");

        ComparisonMetricsResult result = service.metrics("PORTFOLIO:1", "PORTFOLIO:1", "1M");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.EMPTY);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.riskFreeRate()).isEqualByComparingTo("0.40");
        assertThat(result.riskFreeSource()).isEqualTo("test source");
    }

    @Test
    void portfoliosWithDifferentBaseCurrenciesKeepTheirOwnCurrencyAndAreNoted() {
        portfolio(1L, "TRY");
        portfolio(2L, "USD");
        buy(1L, "AAA", "10", "100", "2026-11-20");
        trade(2L, PortfolioTransactionAction.BUY, "BBB", "10", "50", "USD", "2026-11-20");
        history("AAA", "2026-11-20", "100", "2026-11-26", "100", "2026-11-27", "110");
        history("BBB", "2026-11-20", "50", "2026-11-26", "50", "2026-11-27", "55");

        ReturnsHeatmapResult result = service.heatmap("PORTFOLIO:1,PORTFOLIO:2", "1D");

        assertThat(result.currency()).isNull();
        assertThat(result.notes()).contains(MIXED_ENTITIES_NOTE);
        assertCell(result.rows().get(0).values().get(0), "0.100000");
        assertCell(result.rows().get(1).values().get(0), "0.100000");
    }

    @Test
    void theCorrelationMatrixHasOneLabelPerRefAndNullsForBenchmarks() {
        portfolio(1L, "TRY");
        portfolio(2L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-10-20");
        buy(2L, "AAA", "3", "100", "2026-10-20");
        alternatingHistory("AAA");

        CorrelationMatrixResult result = service.correlationMatrix("PORTFOLIO:1,PORTFOLIO:2,BENCHMARK:bist100");

        assertThat(result.labels()).containsExactly("P1", "P2", "BIST100");
        assertThat(result.matrix()).hasSize(3);
        String[][] expected = {{"1.0000", "1.0000", null}, {"1.0000", "1.0000", null}, {null, null, null}};
        for (int i = 0; i < 3; i++) {
            assertThat(result.matrix().get(i)).hasSize(3);
            for (int j = 0; j < 3; j++) {
                assertCell(result.matrix().get(i).get(j), expected[i][j]);
            }
        }
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.notes()).contains(BIST_NOTE);
        assertThat(result.asOf()).isEqualTo(OBSERVED);
    }

    @Test
    void riskReturnHasOnePointPerRefInRequestOrder() {
        portfolio(1L, "TRY");
        buy(1L, "AAA", "10", "100", "2026-10-20");
        alternatingHistory("AAA");

        RiskReturnResult result = service.riskReturn("PORTFOLIO:1,BENCHMARK:BIST100,ALL", "1M");

        assertThat(result.points()).extracting(RiskReturnResult.Point::ref)
                .containsExactly("PORTFOLIO:1", "BENCHMARK:BIST100", "ALL");
        assertThat(result.points()).extracting(RiskReturnResult.Point::label)
                .containsExactly("P1", "BIST100", "Toplam portföy");
        assertCell(result.points().get(0).volatility(), "1.539540");
        assertCell(result.points().get(0).periodReturn(), "-0.090909");
        assertCell(result.points().get(1).volatility(), null);
        assertCell(result.points().get(1).periodReturn(), null);
        assertCell(result.points().get(2).volatility(), "1.539540");
        assertCell(result.points().get(2).periodReturn(), "-0.090909");
        assertThat(result.status()).isEqualTo(AnalyticsStatus.PARTIAL);
        assertThat(result.notes()).contains(BIST_NOTE);
    }

    // -------------------------------------------------------------- benchmarks

    @Test
    void benchmarksAreUnavailableWithoutAnApprovedSource() {
        BenchmarksResult result = service.benchmarks();

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.currency()).isNull();
        assertThat(result.items()).isEmpty();
        assertThat(result.notes()).containsExactly("no benchmark has an approved data source (UI2-Q8)");
        assertThat(result.asOf()).isEqualTo(NOW);
        verifyNoInteractions(portfolioPort, transactionPort, priceRefresh);
    }

    @Test
    void aRequestOfBenchmarksOnlyNeedsNoPortfolioData() {
        RiskReturnResult result = service.riskReturn("BENCHMARK:BIST100,BENCHMARK:XU030", "1M");

        assertThat(result.status()).isEqualTo(AnalyticsStatus.UNAVAILABLE);
        assertThat(result.points()).hasSize(2);
        assertThat(result.notes()).contains(BIST_NOTE,
                "BENCHMARK:XU030: no benchmark series has an approved source (UI2-Q8)");
        assertThat(result.currency()).isNull();
        assertThat(result.asOf()).isEqualTo(NOW);
        verifyNoInteractions(portfolioPort, transactionPort, priceRefresh);
    }
}

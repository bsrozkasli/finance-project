package com.ozkaslibasar.financeproject.adapter.inbound.rest;

import com.ozkaslibasar.financeproject.contract.ContractFixtures;
import com.ozkaslibasar.financeproject.domain.model.PortfolioAssetType;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationBy;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationSlice;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.CompositionResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.GainItem;
import com.ozkaslibasar.financeproject.domain.model.analytics.GainsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingAnalysis;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsAnalysisResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsSort;
import com.ozkaslibasar.financeproject.domain.model.analytics.MarketScope;
import com.ozkaslibasar.financeproject.domain.model.analytics.MonthlyReturnsResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.OverviewResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PinResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSummaryResult;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.model.analytics.RiskLevelFilter;
import com.ozkaslibasar.financeproject.domain.model.analytics.ValuedHolding;
import com.ozkaslibasar.financeproject.domain.port.outbound.JournalTradePort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import com.ozkaslibasar.financeproject.domain.service.PortfolioAnalyticsService;
import com.ozkaslibasar.financeproject.domain.service.PortfolioLedgerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.TreeMap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pins the redesign S1 portfolio analytics wire shapes to docs/contracts/fixtures. The use case is mocked
 * (it is the domain boundary); {@link PortfolioManagementController} is included to prove route coexistence.
 */
@WebMvcTest(controllers = {PortfolioAnalyticsController.class, PortfolioManagementController.class})
class PortfolioAnalyticsControllerTest {

    private static final Instant AS_OF = Instant.parse("2026-10-17T10:00:00Z");
    private static final List<String> NOTES = List.of("cash is not modelled by the ledger");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PortfolioAnalyticsService service;

    // dependencies of PortfolioManagementController
    @MockitoBean
    private PortfolioPort portfolioPort;
    @MockitoBean
    private PortfolioTransactionPort transactionPort;
    @MockitoBean
    private PortfolioLedgerService ledgerService;
    @MockitoBean
    private JournalTradePort journalTradePort;

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private String body(String url) throws Exception {
        return mockMvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    // ---------------------------------------------------------------- overview

    @Test
    void overviewMatchesFixtureAndOmitsNullMarketButCarriesTheCriticalRiskCount() throws Exception {
        OverviewResult.Card card = new OverviewResult.Card(1L, "Main", "TRY", true, AnalyticsStatus.AVAILABLE, 2,
                d("1500.5"), d("20.25"), d("0.013681"), d("0.1"), null, null, true);
        when(service.overview(MarketScope.ALL, null, null, 50, 0)).thenReturn(new OverviewResult(
                AnalyticsStatus.AVAILABLE, AS_OF, "TRY", NOTES, 1, List.of(card),
                new OverviewResult.Aggregate(1, d("1500.5"), d("20.25"), d("0.013681"), 1)));

        String json = body("/api/v1/portfolios/overview");

        ContractFixtures.assertSameShape("redesign-portfolio-overview.json", json);
        mockMvc.perform(get("/api/v1/portfolios/overview"))
                .andExpect(jsonPath("$.asOf").value("2026-10-17T10:00:00Z"))
                .andExpect(jsonPath("$.items[0].market").doesNotExist())
                .andExpect(jsonPath("$.aggregate.criticalRiskCount").value(1))
                .andExpect(jsonPath("$.items[0].riskScore").value((Object) null))
                .andExpect(jsonPath("$.items[0].pricingComplete").value(true));
    }

    @Test
    void overviewPassesQueryParameters() throws Exception {
        when(service.overview(any(), any(), any(), anyInt(), anyInt())).thenReturn(new OverviewResult(
                AnalyticsStatus.EMPTY, AS_OF, null, List.of(), 0, List.of(),
                new OverviewResult.Aggregate(0, null, null, null, null)));

        mockMvc.perform(get("/api/v1/portfolios/overview?market=BIST&pinned=true&riskLevel=HIGH&limit=10&offset=5"))
                .andExpect(status().isOk());

        verify(service).overview(MarketScope.BIST, true, RiskLevelFilter.HIGH, 10, 5);
    }

    @Test
    void overviewRejectsInvalidBoundsAndEnums() throws Exception {
        doThrow(new IllegalArgumentException("limit")).when(service).overview(any(), any(), any(), eq(0), anyInt());
        doThrow(new IllegalArgumentException("limit")).when(service).overview(any(), any(), any(), eq(201), anyInt());
        doThrow(new IllegalArgumentException("offset")).when(service).overview(any(), any(), any(), anyInt(), eq(-1));

        mockMvc.perform(get("/api/v1/portfolios/overview?limit=0")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/overview?limit=201")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/overview?offset=-1")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/overview?market=MARS")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/overview?riskLevel=EXTREME")).andExpect(status().isBadRequest());
    }

    @Test
    void overviewDoesNotCollideWithManagementRoutes() throws Exception {
        when(service.overview(any(), any(), any(), anyInt(), anyInt())).thenReturn(new OverviewResult(
                AnalyticsStatus.EMPTY, AS_OF, null, List.of(), 0, List.of(),
                new OverviewResult.Aggregate(0, null, null, null, null)));
        when(portfolioPort.findByUserId("default")).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/portfolios/overview")).andExpect(jsonPath("$.status").value("EMPTY"));
        // the management list route still answers a bare GET
        mockMvc.perform(get("/api/v1/portfolios")).andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
        verify(portfolioPort).findByUserId("default");
    }

    // ---------------------------------------------------------------- pin

    @Test
    void pinMatchesFixture() throws Exception {
        when(service.setPinned(1L, true)).thenReturn(new PinResult(1L, true));

        String json = mockMvc.perform(put("/api/v1/portfolios/1/pin").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pinned\":true}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        ContractFixtures.assertSameShape("redesign-portfolio-pin.json", json);
    }

    @Test
    void pinRejectsMissingFieldAndMissingBody() throws Exception {
        mockMvc.perform(put("/api/v1/portfolios/1/pin").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/v1/portfolios/1/pin").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void pinUnknownPortfolioIs404WithStandardBody() throws Exception {
        when(service.setPinned(eq(9L), anyBoolean())).thenThrow(new NoSuchElementException("Portfolio not found: 9"));

        mockMvc.perform(put("/api/v1/portfolios/9/pin").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pinned\":false}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value("Portfolio not found: 9"))
                .andExpect(jsonPath("$.path").value("/api/v1/portfolios/9/pin"));
    }

    // ---------------------------------------------------------------- summary

    private static ValuedHolding holding(String symbol, boolean priced) {
        return new ValuedHolding(symbol, PortfolioAssetType.US_STOCK, d("1"), d("1"), d("1"), "TRY",
                new PriceSeries(symbol, "TRY", new TreeMap<>(), null),
                priced ? d("2") : null, null, null, priced ? d("2") : null, null, null, null);
    }

    private static PortfolioSummaryResult summaryResult(AnalyticsStatus status, boolean nulls, List<String> unpriced) {
        List<ValuedHolding> holdings = new ArrayList<>();
        holdings.add(holding("AAPL", true));
        unpriced.forEach(s -> holdings.add(holding(s, false)));
        PortfolioSnapshot snapshot = new PortfolioSnapshot(status, AS_OF, "TRY", NOTES, holdings,
                nulls ? null : d("1500.5"), nulls ? null : d("20.25"), nulls ? null : d("0.013681"),
                nulls ? null : d("150.5"), nulls ? null : d("0.1115"));
        return new PortfolioSummaryResult(snapshot, d("12.5"));
    }

    @Test
    void summaryMatchesFixture() throws Exception {
        when(service.summary(1L)).thenReturn(summaryResult(AnalyticsStatus.AVAILABLE, false, List.of("XYZ")));

        String json = body("/api/v1/portfolios/1/summary");

        ContractFixtures.assertSameShape("redesign-portfolio-summary.json", json);
        mockMvc.perform(get("/api/v1/portfolios/1/summary"))
                .andExpect(jsonPath("$.cash").value((Object) null))
                .andExpect(jsonPath("$.pricingComplete").value(true))
                .andExpect(jsonPath("$.unpricedSymbols[0]").value("XYZ"))
                .andExpect(jsonPath("$.realizedPnlYtd").value(12.5))
                .andExpect(jsonPath("$.portfolioId").value(1));
    }

    @Test
    void summaryDegradedSnapshotKeepsNullTotalsAndIncompletePricing() throws Exception {
        when(service.summary(1L)).thenReturn(summaryResult(AnalyticsStatus.UNAVAILABLE, true, List.of("AAA", "BBB")));

        mockMvc.perform(get("/api/v1/portfolios/1/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.value").value((Object) null))
                .andExpect(jsonPath("$.dayChange").value((Object) null))
                .andExpect(jsonPath("$.unrealizedPnl").value((Object) null))
                .andExpect(jsonPath("$.pricingComplete").value(false))
                .andExpect(jsonPath("$.unpricedSymbols.length()").value(2));
    }

    @Test
    void summaryEmptyPortfolioCountsAsPricingComplete() throws Exception {
        PortfolioSnapshot snapshot = new PortfolioSnapshot(AnalyticsStatus.EMPTY, AS_OF, "TRY", List.of(), List.of(),
                null, null, null, null, null);
        when(service.summary(1L)).thenReturn(new PortfolioSummaryResult(snapshot, BigDecimal.ZERO));

        mockMvc.perform(get("/api/v1/portfolios/1/summary"))
                .andExpect(jsonPath("$.pricingComplete").value(true))
                .andExpect(jsonPath("$.unpricedSymbols").isEmpty());
    }

    // ---------------------------------------------------------------- allocation

    @Test
    void allocationMatchesFixture() throws Exception {
        when(service.allocation(1L, AllocationBy.HOLDING)).thenReturn(new AllocationResult(
                AnalyticsStatus.AVAILABLE, AS_OF, "TRY", NOTES, d("1500.5"), d("0.25"),
                List.of(new AllocationSlice("AAPL", "AAPL", d("900.3"), d("0.6")),
                        new AllocationSlice("MSFT", "MSFT", d("600.2"), d("0.4")))));

        ContractFixtures.assertSameShape("redesign-portfolio-allocation.json",
                body("/api/v1/portfolios/1/allocation?by=HOLDING"));
    }

    @Test
    void allocationRequiresValidBy() throws Exception {
        mockMvc.perform(get("/api/v1/portfolios/1/allocation")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/1/allocation?by=FOO")).andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- gains

    @Test
    void gainsMatchesFixture() throws Exception {
        when(service.gains(1L)).thenReturn(new GainsResult(AnalyticsStatus.AVAILABLE, AS_OF, "TRY", NOTES, 1, 1,
                d("100.5"), List.of(new GainItem("AAPL", d("150.5"), d("0.2")),
                new GainItem("MSFT", d("-50"), d("-0.05")))));

        ContractFixtures.assertSameShape("redesign-portfolio-gains.json", body("/api/v1/portfolios/1/gains"));
    }

    // ---------------------------------------------------------------- monthly returns

    @Test
    void monthlyReturnsMatchesFixtureAndDefaultsTo12Months() throws Exception {
        when(service.monthlyReturns(1L, 12)).thenReturn(new MonthlyReturnsResult(AnalyticsStatus.AVAILABLE, AS_OF,
                "TRY", List.of("test note"),
                List.of(new MonthlyReturnsResult.Item("2026-09", d("0.05")),
                        new MonthlyReturnsResult.Item("2026-10", d("-0.02"))),
                1, new MonthlyReturnsResult.MonthValue("2026-09", d("0.05")),
                new MonthlyReturnsResult.MonthValue("2026-10", d("-0.02"))));

        ContractFixtures.assertSameShape("redesign-portfolio-monthly-returns.json",
                body("/api/v1/portfolios/1/monthly-returns"));
        verify(service).monthlyReturns(1L, 12);
    }

    @Test
    void monthlyReturnsRejectsOutOfRangeMonths() throws Exception {
        doThrow(new IllegalArgumentException("months")).when(service).monthlyReturns(anyLong(), eq(0));
        doThrow(new IllegalArgumentException("months")).when(service).monthlyReturns(anyLong(), eq(61));

        mockMvc.perform(get("/api/v1/portfolios/1/monthly-returns?months=0")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/1/monthly-returns?months=61")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/1/monthly-returns?months=abc")).andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- holdings analysis

    @Test
    void holdingsAnalysisMatchesFixtureAndDefaultsToWeight() throws Exception {
        HoldingAnalysis row = new HoldingAnalysis("AAPL", "Apple Inc.", "Technology", d("10"), d("90"), d("110"),
                d("1100"), d("0.6"), d("11"), d("0.01"), d("0.02"), d("0.03"), d("200"), d("0.2222"), d("2.5"));
        when(service.holdingsAnalysis(1L, HoldingsSort.WEIGHT)).thenReturn(
                new HoldingsAnalysisResult(AnalyticsStatus.AVAILABLE, AS_OF, "TRY", NOTES, List.of(row)));

        String json = body("/api/v1/portfolios/1/holdings/analysis");

        ContractFixtures.assertSameShape("redesign-portfolio-holdings-analysis.json", json);
        mockMvc.perform(get("/api/v1/portfolios/1/holdings/analysis"))
                .andExpect(jsonPath("$.cashWeight").value((Object) null));
        mockMvc.perform(get("/api/v1/portfolios/1/holdings/analysis?sort=FOO")).andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- composition history

    @Test
    void compositionHistoryMatchesFixtureAndFormatsDates() throws Exception {
        when(service.compositionHistory(1L, 6, 5)).thenReturn(new CompositionResult(AnalyticsStatus.AVAILABLE, AS_OF,
                "TRY", List.of("test note"),
                List.of(LocalDate.parse("2026-10-09"), LocalDate.parse("2026-10-16")),
                List.of(new CompositionResult.Series("AAPL", List.of(d("1000"), d("1100.5"))),
                        new CompositionResult.Series("OTHERS", Arrays.asList(d("0"), null)))));

        String json = body("/api/v1/portfolios/1/composition-history");

        ContractFixtures.assertSameShape("redesign-portfolio-composition-history.json", json);
        mockMvc.perform(get("/api/v1/portfolios/1/composition-history"))
                .andExpect(jsonPath("$.dates[0]").value("2026-10-09"))
                .andExpect(jsonPath("$.series[1].values[1]").value((Object) null));
    }

    @Test
    void compositionHistoryRejectsOutOfRangeTop() throws Exception {
        doThrow(new IllegalArgumentException("top")).when(service).compositionHistory(anyLong(), anyInt(), eq(11));
        doThrow(new IllegalArgumentException("months")).when(service).compositionHistory(anyLong(), eq(37), anyInt());

        mockMvc.perform(get("/api/v1/portfolios/1/composition-history?top=11")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/1/composition-history?months=37")).andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- 404 on every portfolio route

    @Test
    void unknownPortfolioIs404OnEveryPortfolioRoute() throws Exception {
        NoSuchElementException missing = new NoSuchElementException("Portfolio not found: 9");
        when(service.summary(9L)).thenThrow(missing);
        when(service.allocation(eq(9L), any())).thenThrow(missing);
        when(service.gains(9L)).thenThrow(missing);
        when(service.monthlyReturns(eq(9L), anyInt())).thenThrow(missing);
        when(service.holdingsAnalysis(eq(9L), any())).thenThrow(missing);
        when(service.compositionHistory(eq(9L), anyInt(), anyInt())).thenThrow(missing);

        for (String route : List.of("summary", "allocation?by=SECTOR", "gains", "monthly-returns",
                "holdings/analysis", "composition-history")) {
            mockMvc.perform(get("/api/v1/portfolios/9/" + route))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.message").value("Portfolio not found: 9"))
                    .andExpect(jsonPath("$.path").value("/api/v1/portfolios/9/" + route.split("\\?")[0]));
        }
    }
}

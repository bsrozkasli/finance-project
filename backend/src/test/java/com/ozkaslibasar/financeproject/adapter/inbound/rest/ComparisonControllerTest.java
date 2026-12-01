package com.ozkaslibasar.financeproject.adapter.inbound.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ozkaslibasar.financeproject.contract.ContractFixtures;
import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.comparison.BenchmarksResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonMetricsResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.CorrelationMatrixResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.EntityMetrics;
import com.ozkaslibasar.financeproject.domain.model.comparison.ReturnsHeatmapResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskReturnResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.Side;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPositionPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import com.ozkaslibasar.financeproject.domain.service.ComparisonService;
import com.ozkaslibasar.financeproject.domain.service.PortfolioLedgerService;
import com.ozkaslibasar.financeproject.domain.service.PriceRefreshService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pins the redesign S3 comparison wire shapes to docs/contracts/fixtures. The use case is mocked (it is the domain
 * boundary), so the parameter errors and the unknown portfolio are stubbed with the exceptions the service raises.
 * The dashboard controller is loaded too, to prove {@code /portfolio/performance/comparison} is not captured by the
 * new {@code /comparison/...} routes.
 */
@WebMvcTest(controllers = {ComparisonController.class, PortfolioDashboardController.class})
class ComparisonControllerTest {

    private static final Instant AS_OF = Instant.parse("2026-11-27T21:00:00Z");
    private static final String UNKNOWN = "Portfolio not found: 9";
    private static final String BAD_REF = "invalid ref bogus";
    private static final String BAD_PERIOD = "invalid period 2Y";
    private static final String BAD_WINDOW = "invalid window 2W";
    private static final String BAD_LIST = "refs must contain 1 to 10 entries";
    private static final List<String> METRIC_KEYS = List.of("periodReturn", "volatility", "sharpe", "maxDrawdown",
            "beta", "bestDay", "worstDay", "positiveDayRatio");
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ComparisonService service;

    // dependencies of PortfolioDashboardController
    @MockitoBean
    private PortfolioPositionPort positionPort;
    @MockitoBean
    private PortfolioPort portfolioPort;
    @MockitoBean
    private PortfolioTransactionPort transactionPort;
    @MockitoBean
    private PortfolioLedgerService ledgerService;
    @MockitoBean
    private PriceRefreshService priceRefreshService;

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private String body(String url) throws Exception {
        return mockMvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static void expectStandardError(ResultActions result, int status, String error, String message, String path)
            throws Exception {
        result.andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.path").value(path))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    // ---------------------------------------------------------------- stubs

    private static EntityMetrics entity(String ref, String label, String sharpe) {
        return new EntityMetrics(ref, label, d("0.213400"), d("0.184200"), sharpe == null ? null : d(sharpe),
                d("-0.112700"), null, d("0.041200"), d("-0.038600"), d("0.543800"));
    }

    private static LinkedHashMap<String, Side> better() {
        LinkedHashMap<String, Side> better = new LinkedHashMap<>();
        better.put("periodReturn", Side.A);
        better.put("volatility", Side.A);
        better.put("sharpe", Side.B);
        better.put("maxDrawdown", Side.A);
        better.put("beta", Side.NONE);
        better.put("bestDay", Side.B);
        better.put("worstDay", Side.A);
        better.put("positiveDayRatio", Side.A);
        return better;
    }

    private static ComparisonMetricsResult metricsResult(BigDecimal correlation, String sharpeA) {
        return new ComparisonMetricsResult(AnalyticsStatus.AVAILABLE, AS_OF, "TRY", List.of("test note"),
                d("0.35"), "test configuration", correlation, entity("PORTFOLIO:1", "Main", sharpeA),
                entity("BENCHMARK:BIST100", "BIST 100", "0.6873"), better());
    }

    private static CorrelationMatrixResult matrixResult() {
        return new CorrelationMatrixResult(AnalyticsStatus.AVAILABLE, AS_OF, "TRY", List.of("test note"),
                List.of("Main", "Growth", "Toplam portföy"), List.of(
                Arrays.asList(d("1"), d("0.8123"), null),
                Arrays.asList(d("0.8123"), d("1"), d("0.8861")),
                Arrays.asList(null, d("0.8861"), d("1"))));
    }

    private static RiskReturnResult riskReturnResult() {
        return new RiskReturnResult(AnalyticsStatus.PARTIAL, AS_OF, "TRY", List.of("test note"), List.of(
                new RiskReturnResult.Point("PORTFOLIO:1", "Main", d("0.184200"), d("0.213400")),
                new RiskReturnResult.Point("ALL", "Toplam portföy", null, null)));
    }

    private static ReturnsHeatmapResult heatmapResult() {
        return new ReturnsHeatmapResult(AnalyticsStatus.AVAILABLE, AS_OF, "TRY", List.of("test note"),
                List.of("1D", "1W", "1M", "3M", "1Y"), List.of(
                new ReturnsHeatmapResult.Row("PORTFOLIO:1", "Main",
                        Arrays.asList(d("0.004200"), d("-0.012500"), d("0.038100"), d("0.091700"), null)),
                new ReturnsHeatmapResult.Row("ALL", "Toplam portföy",
                        Arrays.asList(d("0.003100"), d("-0.008700"), d("0.029600"), d("0.075400"), d("0.186200")))));
    }

    // ---------------------------------------------------------------- benchmarks

    @Test
    void benchmarksMatchFixtureAndCarryExactlyStatusAsOfAndItems() throws Exception {
        when(service.benchmarks()).thenReturn(new BenchmarksResult(AnalyticsStatus.AVAILABLE, AS_OF, null,
                List.of(), List.of(new BenchmarksResult.Benchmark("BIST100", "BIST 100", "INDEX", "TRY", "stub"))));

        String json = body("/api/v1/benchmarks");

        ContractFixtures.assertSameShape("redesign-benchmarks.json", json);
        mockMvc.perform(get("/api/v1/benchmarks"))
                .andExpect(jsonPath("$.items[0].code").value("BIST100"))
                .andExpect(jsonPath("$.items[0].name").value("BIST 100"))
                .andExpect(jsonPath("$.items[0].kind").value("INDEX"))
                .andExpect(jsonPath("$.items[0].currency").value("TRY"))
                .andExpect(jsonPath("$.items[0].source").value("stub"));
    }

    @Test
    void benchmarksWithoutAnApprovedSourceAreUnavailableWithEmptyItems() throws Exception {
        when(service.benchmarks()).thenReturn(new BenchmarksResult(AnalyticsStatus.UNAVAILABLE, AS_OF, null,
                List.of("no benchmark has an approved data source (UI2-Q8)"), List.of()));

        mockMvc.perform(get("/api/v1/benchmarks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.asOf").value("2026-11-27T21:00:00Z"))
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    // ---------------------------------------------------------------- heatmap

    @Test
    void heatmapMatchesFixtureKeepsNullWindowsAndPassesTheRawParameters() throws Exception {
        when(service.heatmap("PORTFOLIO:1,ALL", "1D,1W,1M,3M,1Y")).thenReturn(heatmapResult());

        String json = body("/api/v1/returns/heatmap?refs=PORTFOLIO:1,ALL&windows=1D,1W,1M,3M,1Y");

        ContractFixtures.assertSameShape("redesign-returns-heatmap.json", json);
        mockMvc.perform(get("/api/v1/returns/heatmap?refs=PORTFOLIO:1,ALL&windows=1D,1W,1M,3M,1Y"))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.asOf").value("2026-11-27T21:00:00Z"))
                .andExpect(jsonPath("$.currency").value("TRY"))
                .andExpect(jsonPath("$.windows[4]").value("1Y"))
                .andExpect(jsonPath("$.rows[0].ref").value("PORTFOLIO:1"))
                .andExpect(jsonPath("$.rows[0].values[1]").value(-0.0125))
                .andExpect(jsonPath("$.rows[0].values[4]").value((Object) null))
                .andExpect(jsonPath("$.rows[1].label").value("Toplam portföy"));
        verify(service, times(2)).heatmap("PORTFOLIO:1,ALL", "1D,1W,1M,3M,1Y");
    }

    @Test
    void heatmapPassesNullWhenTheWindowsAreOmitted() throws Exception {
        when(service.heatmap("ALL", null)).thenReturn(heatmapResult());

        mockMvc.perform(get("/api/v1/returns/heatmap?refs=ALL")).andExpect(status().isOk());

        verify(service).heatmap("ALL", null);
    }

    @Test
    void heatmapRejectsAnInvalidRefWindowOrListWith400AndTheStandardBody() throws Exception {
        when(service.heatmap("bogus", null)).thenThrow(new IllegalArgumentException(BAD_REF));
        when(service.heatmap("ALL", "2W")).thenThrow(new IllegalArgumentException(BAD_WINDOW));
        when(service.heatmap("", null)).thenThrow(new IllegalArgumentException(BAD_LIST));

        expectStandardError(mockMvc.perform(get("/api/v1/returns/heatmap?refs=bogus"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_REF, "/api/v1/returns/heatmap");
        expectStandardError(mockMvc.perform(get("/api/v1/returns/heatmap?refs=ALL&windows=2W"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_WINDOW, "/api/v1/returns/heatmap");
        expectStandardError(mockMvc.perform(get("/api/v1/returns/heatmap?refs="))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_LIST, "/api/v1/returns/heatmap");
    }

    @Test
    void heatmapOfAnUnknownPortfolioIs404WithTheStandardBody() throws Exception {
        when(service.heatmap("PORTFOLIO:9", null)).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(mockMvc.perform(get("/api/v1/returns/heatmap?refs=PORTFOLIO:9"))
                        .andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/returns/heatmap");
    }

    @Test
    void heatmapWithoutRefsIs400WithTheStandardBody() throws Exception {
        expectStandardError(mockMvc.perform(get("/api/v1/returns/heatmap")).andExpect(status().isBadRequest()),
                400, "Bad Request", "Required parameter 'refs' is missing", "/api/v1/returns/heatmap");
        verifyNoInteractions(service);
    }

    // ---------------------------------------------------------------- comparison metrics

    @Test
    void metricsMatchFixtureAndSerializeBetterAsAnObjectKeyedByMetricInWireOrder() throws Exception {
        when(service.metrics("PORTFOLIO:1", "BENCHMARK:BIST100", "1Y")).thenReturn(metricsResult(d("0.8123"), "1.2318"));

        String json = body("/api/v1/comparison/metrics?a=PORTFOLIO:1&b=BENCHMARK:BIST100&period=1Y");

        ContractFixtures.assertSameShape("redesign-comparison-metrics.json", json);
        JsonNode better = JSON.readTree(json).get("better");
        assertThat(better.isObject()).isTrue();
        List<String> keys = new ArrayList<>();
        better.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).containsExactlyElementsOf(METRIC_KEYS);
        assertThat(better.get("periodReturn").asText()).isEqualTo("A");
        assertThat(better.get("sharpe").asText()).isEqualTo("B");
        assertThat(better.get("beta").asText()).isEqualTo("NONE");
        mockMvc.perform(get("/api/v1/comparison/metrics?a=PORTFOLIO:1&b=BENCHMARK:BIST100&period=1Y"))
                .andExpect(jsonPath("$.riskFreeRate").value(0.35))
                .andExpect(jsonPath("$.riskFreeSource").value("test configuration"))
                .andExpect(jsonPath("$.correlation").value(0.8123))
                .andExpect(jsonPath("$.a.ref").value("PORTFOLIO:1"))
                .andExpect(jsonPath("$.a.label").value("Main"))
                .andExpect(jsonPath("$.a.periodReturn").value(0.2134))
                .andExpect(jsonPath("$.a.sharpe").value(1.2318))
                .andExpect(jsonPath("$.b.ref").value("BENCHMARK:BIST100"));
    }

    @Test
    void metricsKeepUnknownValuesAsNullAndPassNullForAnOmittedPeriod() throws Exception {
        when(service.metrics("PORTFOLIO:1", "ALL", null)).thenReturn(metricsResult(null, null));

        String json = body("/api/v1/comparison/metrics?a=PORTFOLIO:1&b=ALL");

        ContractFixtures.assertSameShape("redesign-comparison-metrics.json", json);
        mockMvc.perform(get("/api/v1/comparison/metrics?a=PORTFOLIO:1&b=ALL"))
                .andExpect(jsonPath("$.correlation").value((Object) null))
                .andExpect(jsonPath("$.a.sharpe").value((Object) null))
                .andExpect(jsonPath("$.a.beta").value((Object) null));
        verify(service, times(2)).metrics("PORTFOLIO:1", "ALL", null);
    }

    @Test
    void metricsRejectAnInvalidRefOrPeriodWith400AndTheStandardBody() throws Exception {
        when(service.metrics("bogus", "ALL", null)).thenThrow(new IllegalArgumentException(BAD_REF));
        when(service.metrics("ALL", "ALL", "2Y")).thenThrow(new IllegalArgumentException(BAD_PERIOD));

        expectStandardError(mockMvc.perform(get("/api/v1/comparison/metrics?a=bogus&b=ALL"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_REF, "/api/v1/comparison/metrics");
        expectStandardError(mockMvc.perform(get("/api/v1/comparison/metrics?a=ALL&b=ALL&period=2Y"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_PERIOD, "/api/v1/comparison/metrics");
    }

    @Test
    void metricsOfAnUnknownPortfolioIs404WithTheStandardBody() throws Exception {
        when(service.metrics("PORTFOLIO:9", "ALL", null)).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(mockMvc.perform(get("/api/v1/comparison/metrics?a=PORTFOLIO:9&b=ALL"))
                        .andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/comparison/metrics");
    }

    @Test
    void metricsWithoutAOrBIs400WithTheStandardBody() throws Exception {
        expectStandardError(mockMvc.perform(get("/api/v1/comparison/metrics?b=ALL"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", "Required parameter 'a' is missing", "/api/v1/comparison/metrics");
        expectStandardError(mockMvc.perform(get("/api/v1/comparison/metrics?a=ALL"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", "Required parameter 'b' is missing", "/api/v1/comparison/metrics");
        verifyNoInteractions(service);
    }

    // ---------------------------------------------------------------- correlation matrix

    @Test
    void correlationMatrixMatchesFixtureAndKeepsAnEvidenceFreeCellAsNull() throws Exception {
        when(service.correlationMatrix("PORTFOLIO:1,PORTFOLIO:2,ALL")).thenReturn(matrixResult());

        String json = body("/api/v1/comparison/correlation-matrix?refs=PORTFOLIO:1,PORTFOLIO:2,ALL");

        ContractFixtures.assertSameShape("redesign-correlation-matrix.json", json);
        mockMvc.perform(get("/api/v1/comparison/correlation-matrix?refs=PORTFOLIO:1,PORTFOLIO:2,ALL"))
                .andExpect(jsonPath("$.labels[2]").value("Toplam portföy"))
                .andExpect(jsonPath("$.matrix[0][0]").value(1))
                .andExpect(jsonPath("$.matrix[0][1]").value(0.8123))
                .andExpect(jsonPath("$.matrix[0][2]").value((Object) null))
                .andExpect(jsonPath("$.matrix[2][0]").value((Object) null));
    }

    @Test
    void correlationMatrixRejectsAnInvalidRefAndElevenRefsWith400AndTheStandardBody() throws Exception {
        String eleven = String.join(",", Collections.nCopies(11, "ALL"));
        when(service.correlationMatrix("bogus")).thenThrow(new IllegalArgumentException(BAD_REF));
        when(service.correlationMatrix(eleven)).thenThrow(new IllegalArgumentException(BAD_LIST));

        expectStandardError(mockMvc.perform(get("/api/v1/comparison/correlation-matrix?refs=bogus"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_REF, "/api/v1/comparison/correlation-matrix");
        expectStandardError(mockMvc.perform(get("/api/v1/comparison/correlation-matrix?refs=" + eleven))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_LIST, "/api/v1/comparison/correlation-matrix");
        verify(service).correlationMatrix(eleven);
    }

    @Test
    void correlationMatrixOfAnUnknownPortfolioIs404WithTheStandardBody() throws Exception {
        when(service.correlationMatrix("PORTFOLIO:9")).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(mockMvc.perform(get("/api/v1/comparison/correlation-matrix?refs=PORTFOLIO:9"))
                        .andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/comparison/correlation-matrix");
    }

    @Test
    void correlationMatrixWithoutRefsIs400WithTheStandardBody() throws Exception {
        expectStandardError(mockMvc.perform(get("/api/v1/comparison/correlation-matrix"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", "Required parameter 'refs' is missing", "/api/v1/comparison/correlation-matrix");
        verifyNoInteractions(service);
    }

    // ---------------------------------------------------------------- risk and return

    @Test
    void riskReturnMatchesFixtureKeepsUnknownValuesAsNullAndPassesThePeriod() throws Exception {
        when(service.riskReturn("PORTFOLIO:1,ALL", "6M")).thenReturn(riskReturnResult());

        String json = body("/api/v1/comparison/risk-return?refs=PORTFOLIO:1,ALL&period=6M");

        ContractFixtures.assertSameShape("redesign-risk-return.json", json);
        mockMvc.perform(get("/api/v1/comparison/risk-return?refs=PORTFOLIO:1,ALL&period=6M"))
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.points[0].ref").value("PORTFOLIO:1"))
                .andExpect(jsonPath("$.points[0].volatility").value(0.1842))
                .andExpect(jsonPath("$.points[0].periodReturn").value(0.2134))
                .andExpect(jsonPath("$.points[1].volatility").value((Object) null))
                .andExpect(jsonPath("$.points[1].periodReturn").value((Object) null));
    }

    @Test
    void riskReturnPassesNullForAnOmittedPeriod() throws Exception {
        when(service.riskReturn("ALL", null)).thenReturn(riskReturnResult());

        mockMvc.perform(get("/api/v1/comparison/risk-return?refs=ALL")).andExpect(status().isOk());

        verify(service).riskReturn(eq("ALL"), isNull());
    }

    @Test
    void riskReturnRejectsAnInvalidRefOrPeriodWith400AndTheStandardBody() throws Exception {
        when(service.riskReturn("bogus", null)).thenThrow(new IllegalArgumentException(BAD_REF));
        when(service.riskReturn("ALL", "2Y")).thenThrow(new IllegalArgumentException(BAD_PERIOD));

        expectStandardError(mockMvc.perform(get("/api/v1/comparison/risk-return?refs=bogus"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_REF, "/api/v1/comparison/risk-return");
        expectStandardError(mockMvc.perform(get("/api/v1/comparison/risk-return?refs=ALL&period=2Y"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", BAD_PERIOD, "/api/v1/comparison/risk-return");
    }

    @Test
    void riskReturnOfAnUnknownPortfolioIs404WithTheStandardBody() throws Exception {
        when(service.riskReturn(anyString(), isNull())).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(mockMvc.perform(get("/api/v1/comparison/risk-return?refs=PORTFOLIO:9"))
                        .andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/comparison/risk-return");
    }

    @Test
    void riskReturnWithoutRefsIs400WithTheStandardBody() throws Exception {
        expectStandardError(mockMvc.perform(get("/api/v1/comparison/risk-return?period=1Y"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", "Required parameter 'refs' is missing", "/api/v1/comparison/risk-return");
        verifyNoInteractions(service);
    }

    // ---------------------------------------------------------------- route coexistence

    @Test
    void thePortfolioPerformanceComparisonRouteStillResolvesToThePortfolioDashboardController() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        when(portfolioPort.findByUserId("default"))
                .thenReturn(List.of(new Portfolio(10L, "default", "ALFA", "USD", null, false, now, now)));

        mockMvc.perform(get("/api/v1/portfolio/performance/comparison").param("portfolioIds", "10")
                        .param("period", "6M"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.period").value("6M"))
                .andExpect(jsonPath("$.series[0].id").value("10"))
                .andExpect(jsonPath("$.series[0].label").value("ALFA"))
                .andExpect(jsonPath("$.series[0].type").value("PORTFOLIO"));

        verifyNoInteractions(service);
    }
}

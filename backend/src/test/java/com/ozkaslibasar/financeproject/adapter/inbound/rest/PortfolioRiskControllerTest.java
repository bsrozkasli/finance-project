package com.ozkaslibasar.financeproject.adapter.inbound.rest;

import com.ozkaslibasar.financeproject.contract.ContractFixtures;
import com.ozkaslibasar.financeproject.domain.model.analytics.AnalyticsStatus;
import com.ozkaslibasar.financeproject.domain.model.analytics.OverviewResult;
import com.ozkaslibasar.financeproject.domain.model.risk.AlertAction;
import com.ozkaslibasar.financeproject.domain.model.risk.AlertSeverity;
import com.ozkaslibasar.financeproject.domain.model.risk.PortfolioRuleViolationException;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceDirection;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceItem;
import com.ozkaslibasar.financeproject.domain.model.risk.RebalanceResult;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlert;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlertCode;
import com.ozkaslibasar.financeproject.domain.model.risk.RiskAlertsResult;
import com.ozkaslibasar.financeproject.domain.model.risk.SkippedRule;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelItem;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelType;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelsResult;
import com.ozkaslibasar.financeproject.domain.model.risk.StopStatus;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeight;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeightsResult;
import com.ozkaslibasar.financeproject.domain.port.outbound.JournalTradePort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import com.ozkaslibasar.financeproject.domain.service.PortfolioAnalyticsService;
import com.ozkaslibasar.financeproject.domain.service.PortfolioLedgerService;
import com.ozkaslibasar.financeproject.domain.service.PortfolioRiskService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pins the redesign S2 risk, stop, target-weight and rebalance wire shapes to docs/contracts/fixtures. The use case
 * is mocked (it is the domain boundary). The S1 analytics controller and {@link PortfolioManagementController} are
 * loaded too, to prove the new routes coexist with their {@code /portfolios/{portfolioId}/...} mappings.
 */
@WebMvcTest(controllers = {PortfolioRiskController.class, PortfolioAnalyticsController.class,
        PortfolioManagementController.class})
class PortfolioRiskControllerTest {

    private static final Instant AS_OF = Instant.parse("2026-11-27T21:00:00Z");
    private static final String UNKNOWN = "Portfolio not found: 9";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PortfolioRiskService service;

    // dependencies of the S1 analytics controller and of PortfolioManagementController
    @MockitoBean
    private PortfolioAnalyticsService analyticsService;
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

    private ResultActions putJson(String url, String json) throws Exception {
        return mockMvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content(json));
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

    private static StopLevelItem stopItem(String symbol, StopLevelType type, String price, String level,
                                          String distance, StopStatus status) {
        return new StopLevelItem(1L, "Main", symbol, type, price == null ? null : d(price), d(level),
                distance == null ? null : d(distance), status);
    }

    private static StopLevelsResult stopLevelsResult(String currency) {
        return new StopLevelsResult(AnalyticsStatus.PARTIAL, AS_OF, currency, List.of("HS2: levels are in USD"),
                d("0.03"), d("0.07"), List.of(
                stopItem("HS1", StopLevelType.STOP_LOSS, "100", "97.5", "0.025", StopStatus.AT_RISK),
                stopItem("HS2", StopLevelType.STOP_LOSS, "50.25", "48", "0.044776", StopStatus.NEAR),
                stopItem("HS1", StopLevelType.TAKE_PROFIT, "100", "130", "0.3", StopStatus.SAFE),
                stopItem("HS3", StopLevelType.STOP_LOSS, null, "20", null, StopStatus.NA)));
    }

    private static RiskAlertsResult riskAlertsResult() {
        return new RiskAlertsResult(AnalyticsStatus.AVAILABLE, AS_OF, "TRY",
                List.of("risk score awaits owner confirmation (UI2-Q6)"), null, null, "s2-default-2026-11-30",
                new RiskAlertsResult.Counts(1, 1, 1), List.of(
                new RiskAlert(RiskAlertCode.STOP_BREACHED, AlertSeverity.CRITICAL, "Stop seviyesi asildi",
                        "HS1 fiyati zarar durdur seviyesinin altinda.", "HS1", d("-0.012"), d("0"),
                        AlertAction.VIEW_STOP),
                new RiskAlert(RiskAlertCode.HOLDING_CONCENTRATION, AlertSeverity.WARNING, "Tek varlik yogunlasmasi",
                        "HS2 portfoyun %31.2 kadarini olusturuyor (sinir %25.0).", "HS2", d("0.312"), d("0.25"),
                        AlertAction.REVIEW),
                new RiskAlert(RiskAlertCode.UPCOMING_EARNINGS, AlertSeverity.INFO, "Yaklasan bilanco",
                        "HS1 2026-12-03 tarihinde finansal sonuc aciklayacak.", "HS1", null, null,
                        AlertAction.VIEW_CALENDAR)),
                List.of(new SkippedRule(null, RiskAlertCode.HIGH_BETA,
                                "no benchmark series has an approved source (UI2-Q8)"),
                        new SkippedRule(null, RiskAlertCode.LOW_CASH, "cash is not modelled by the ledger"),
                        new SkippedRule(null, RiskAlertCode.IDLE_CASH, "cash is not modelled by the ledger")));
    }

    private static TargetWeightsResult targetWeightsResult(boolean isDefault) {
        return new TargetWeightsResult(AnalyticsStatus.AVAILABLE, AS_OF, "TRY",
                isDefault ? List.of("default policy: equal weight with a 5% cash target") : List.of(), isDefault,
                List.of(new TargetWeight("HS1", d("0.475")), new TargetWeight("HS2", d("0.475")),
                        new TargetWeight("CASH", d("0.05"))));
    }

    private static RebalanceResult rebalanceResult() {
        return new RebalanceResult(AnalyticsStatus.AVAILABLE, AS_OF, "TRY",
                List.of("cash is not modelled by the ledger; holding gaps are measured within the invested part"),
                d("5"), List.of(
                new RebalanceItem("HS1", d("0.6"), d("0.72"), d("-12"), RebalanceDirection.REDUCE, d("-240")),
                new RebalanceItem("HS3", d("0.1"), d("0.01"), d("9"), RebalanceDirection.INCREASE, d("180")),
                new RebalanceItem("HS2", d("0.3"), d("0.27"), d("3"), RebalanceDirection.NONE, null),
                new RebalanceItem("CASH", d("0.05"), null, null, null, null)));
    }

    // ---------------------------------------------------------------- stop levels

    @Test
    void stopLevelsMatchFixtureAndKeepUnpricedEvidenceAsNull() throws Exception {
        when(service.stopLevels(1L)).thenReturn(stopLevelsResult("TRY"));

        String json = body("/api/v1/portfolios/1/stop-levels");

        ContractFixtures.assertSameShape("redesign-stop-levels.json", json);
        mockMvc.perform(get("/api/v1/portfolios/1/stop-levels"))
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.asOf").value("2026-11-27T21:00:00Z"))
                .andExpect(jsonPath("$.thresholds.atRisk").value(0.03))
                .andExpect(jsonPath("$.thresholds.near").value(0.07))
                .andExpect(jsonPath("$.items[0].type").value("STOP_LOSS"))
                .andExpect(jsonPath("$.items[0].portfolioName").value("Main"))
                .andExpect(jsonPath("$.items[0].distance").value(0.025))
                .andExpect(jsonPath("$.items[0].status").value("AT_RISK"))
                .andExpect(jsonPath("$.items[3].price").value((Object) null))
                .andExpect(jsonPath("$.items[3].distance").value((Object) null))
                .andExpect(jsonPath("$.items[3].status").value("NA"));
    }

    @Test
    void stopLevelsOfAnUnknownPortfolioIs404WithStandardBody() throws Exception {
        when(service.stopLevels(9L)).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(mockMvc.perform(get("/api/v1/portfolios/9/stop-levels")).andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/portfolios/9/stop-levels");
    }

    @Test
    void putStopLevelsMatchesFixtureAndPassesSymbolAndBothLevels() throws Exception {
        when(service.putStopLevel(eq(1L), eq("BRK.B"), any(), any())).thenReturn(
                stopItem("HS1", StopLevelType.STOP_LOSS, "100", "97.5", "0.025", StopStatus.AT_RISK));

        String json = putJson("/api/v1/portfolios/1/positions/BRK.B/stop-levels",
                "{\"stopLoss\":97.5,\"takeProfit\":null}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        ContractFixtures.assertSameShape("redesign-stop-level.json", json);
        ArgumentCaptor<BigDecimal> stopLoss = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> takeProfit = ArgumentCaptor.forClass(BigDecimal.class);
        verify(service).putStopLevel(eq(1L), eq("BRK.B"), stopLoss.capture(), takeProfit.capture());
        assertThat(stopLoss.getValue()).isEqualByComparingTo("97.5");
        assertThat(takeProfit.getValue()).isNull();
    }

    @Test
    void putStopLevelsTreatsAnAbsentFieldLikeNull() throws Exception {
        when(service.putStopLevel(eq(1L), eq("HS1"), any(), any())).thenReturn(
                stopItem("HS1", StopLevelType.TAKE_PROFIT, "100", "130", "0.3", StopStatus.SAFE));

        putJson("/api/v1/portfolios/1/positions/HS1/stop-levels", "{\"takeProfit\":130}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("TAKE_PROFIT"));

        ArgumentCaptor<BigDecimal> stopLoss = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> takeProfit = ArgumentCaptor.forClass(BigDecimal.class);
        verify(service).putStopLevel(eq(1L), eq("HS1"), stopLoss.capture(), takeProfit.capture());
        assertThat(stopLoss.getValue()).isNull();
        assertThat(takeProfit.getValue()).isEqualByComparingTo("130");
    }

    @Test
    void putStopLevelsRuleViolationsAre422WithStandardBody() throws Exception {
        String url = "/api/v1/portfolios/1/positions/HS1/stop-levels";
        for (String message : List.of("at least one level is required", "levels must be positive",
                "no open position for HS1")) {
            doThrow(new PortfolioRuleViolationException(message)).when(service)
                    .putStopLevel(eq(1L), eq("HS1"), any(), any());

            expectStandardError(putJson(url, "{\"stopLoss\":0}").andExpect(status().isUnprocessableEntity()),
                    422, "Unprocessable Entity", message, url);
        }
    }

    @Test
    void putStopLevelsOfAnUnknownPortfolioIs404() throws Exception {
        when(service.putStopLevel(eq(9L), any(), any(), any())).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(putJson("/api/v1/portfolios/9/positions/HS1/stop-levels", "{\"stopLoss\":10}")
                        .andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/portfolios/9/positions/HS1/stop-levels");
    }

    @Test
    void putStopLevelsRejectsMalformedAndMissingBodies() throws Exception {
        String url = "/api/v1/portfolios/1/positions/HS1/stop-levels";

        putJson(url, "{\"stopLoss\":\"abc\"}").andExpect(status().isBadRequest());
        putJson(url, "not json").andExpect(status().isBadRequest());
        mockMvc.perform(put(url).contentType(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void deleteStopLevelsIs204WithoutBody() throws Exception {
        mockMvc.perform(delete("/api/v1/portfolios/1/positions/hs1/stop-levels"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        verify(service).deleteStopLevel(1L, "hs1");
    }

    @Test
    void deleteStopLevelsOfAnUnknownPortfolioIs404() throws Exception {
        doThrow(new NoSuchElementException(UNKNOWN)).when(service).deleteStopLevel(9L, "HS1");

        expectStandardError(mockMvc.perform(delete("/api/v1/portfolios/9/positions/HS1/stop-levels"))
                        .andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/portfolios/9/positions/HS1/stop-levels");
    }

    // ---------------------------------------------------------------- upcoming stop levels

    @Test
    void upcomingStopLevelsResolvesMatchesFixtureAndDefaultsToPinnedTopEight() throws Exception {
        when(service.upcomingStopLevels(true, 8)).thenReturn(stopLevelsResult("TRY"));

        String json = body("/api/v1/stop-levels/upcoming");

        ContractFixtures.assertSameShape("redesign-stop-levels.json", json);
        verify(service).upcomingStopLevels(true, 8);
    }

    @Test
    void upcomingStopLevelsPassesQueryParametersAndSerializesAMixedCurrencyAsNull() throws Exception {
        when(service.upcomingStopLevels(false, 3)).thenReturn(stopLevelsResult(null));

        mockMvc.perform(get("/api/v1/stop-levels/upcoming?pinned=false&limit=3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value((Object) null));

        verify(service).upcomingStopLevels(false, 3);
    }

    @Test
    void upcomingStopLevelsRejectsOutOfRangeAndMalformedParameters() throws Exception {
        doThrow(new IllegalArgumentException("limit must be between 1 and 50")).when(service)
                .upcomingStopLevels(anyBoolean(), eq(0));
        doThrow(new IllegalArgumentException("limit must be between 1 and 50")).when(service)
                .upcomingStopLevels(anyBoolean(), eq(51));

        expectStandardError(mockMvc.perform(get("/api/v1/stop-levels/upcoming?limit=0"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", "limit must be between 1 and 50", "/api/v1/stop-levels/upcoming");
        mockMvc.perform(get("/api/v1/stop-levels/upcoming?limit=51")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/stop-levels/upcoming?limit=abc")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/stop-levels/upcoming?pinned=maybe")).andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- risk alerts

    @Test
    void riskAlertsMatchFixtureAndKeepTheUnconfirmedScoreAsNull() throws Exception {
        when(service.riskAlerts(1L, null)).thenReturn(riskAlertsResult());

        String json = body("/api/v1/portfolios/1/risk-alerts");

        ContractFixtures.assertSameShape("redesign-risk-alerts.json", json);
        mockMvc.perform(get("/api/v1/portfolios/1/risk-alerts"))
                .andExpect(jsonPath("$.riskScore").value((Object) null))
                .andExpect(jsonPath("$.riskLevel").value((Object) null))
                .andExpect(jsonPath("$.policyVersion").value("s2-default-2026-11-30"))
                .andExpect(jsonPath("$.counts.critical").value(1))
                .andExpect(jsonPath("$.counts.warning").value(1))
                .andExpect(jsonPath("$.counts.info").value(1))
                .andExpect(jsonPath("$.items[0].code").value("STOP_BREACHED"))
                .andExpect(jsonPath("$.items[0].severity").value("CRITICAL"))
                .andExpect(jsonPath("$.items[0].action").value("VIEW_STOP"))
                .andExpect(jsonPath("$.items[0].observed").value(-0.012))
                .andExpect(jsonPath("$.items[2].observed").value((Object) null))
                .andExpect(jsonPath("$.items[2].limit").value((Object) null))
                .andExpect(jsonPath("$.skipped[0].symbol").value((Object) null))
                .andExpect(jsonPath("$.skipped[0].rule").value("HIGH_BETA"));
    }

    @Test
    void riskAlertsPassTheSeverityFilter() throws Exception {
        when(service.riskAlerts(1L, AlertSeverity.WARNING)).thenReturn(riskAlertsResult());

        mockMvc.perform(get("/api/v1/portfolios/1/risk-alerts?severity=WARNING")).andExpect(status().isOk());

        verify(service).riskAlerts(1L, AlertSeverity.WARNING);
    }

    @Test
    void riskAlertsRejectAnInvalidSeverity() throws Exception {
        mockMvc.perform(get("/api/v1/portfolios/1/risk-alerts?severity=BOGUS")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/1/risk-alerts?severity=warning")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void riskAlertsOfAnUnknownPortfolioIs404() throws Exception {
        when(service.riskAlerts(eq(9L), any())).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(mockMvc.perform(get("/api/v1/portfolios/9/risk-alerts")).andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/portfolios/9/risk-alerts");
    }

    // ---------------------------------------------------------------- target weights

    @Test
    void targetWeightsMatchFixtureAndNameTheFlagIsDefault() throws Exception {
        when(service.targetWeights(1L)).thenReturn(targetWeightsResult(true));

        String json = body("/api/v1/portfolios/1/target-weights");

        ContractFixtures.assertSameShape("redesign-target-weights.json", json);
        mockMvc.perform(get("/api/v1/portfolios/1/target-weights"))
                .andExpect(jsonPath("$.isDefault").value(true))
                .andExpect(jsonPath("$.default").doesNotExist())
                .andExpect(jsonPath("$.targets[0].key").value("HS1"))
                .andExpect(jsonPath("$.targets[0].weight").value(0.475))
                .andExpect(jsonPath("$.targets[2].key").value("CASH"));
    }

    @Test
    void targetWeightsOfAnUnknownPortfolioIs404() throws Exception {
        when(service.targetWeights(9L)).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(mockMvc.perform(get("/api/v1/portfolios/9/target-weights"))
                        .andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/portfolios/9/target-weights");
    }

    @Test
    void putTargetWeightsMatchesFixtureAndPassesTheTargetsInOrder() throws Exception {
        when(service.putTargetWeights(eq(1L), anyList())).thenReturn(targetWeightsResult(false));

        String json = putJson("/api/v1/portfolios/1/target-weights", """
                {"targets":[{"key":"hs1","weight":0.475},{"key":"HS2","weight":0.475},{"key":"CASH","weight":0.05}]}
                """).andExpect(status().isOk()).andExpect(jsonPath("$.isDefault").value(false))
                .andReturn().getResponse().getContentAsString();

        ContractFixtures.assertSameShape("redesign-target-weights.json", json);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TargetWeight>> targets = ArgumentCaptor.forClass(List.class);
        verify(service).putTargetWeights(eq(1L), targets.capture());
        assertThat(targets.getValue()).extracting(TargetWeight::key).containsExactly("hs1", "HS2", "CASH");
        assertThat(targets.getValue().get(0).weight()).isEqualByComparingTo("0.475");
        assertThat(targets.getValue().get(2).weight()).isEqualByComparingTo("0.05");
    }

    @Test
    void putTargetWeightsRuleViolationsAre422WithStandardBody() throws Exception {
        String url = "/api/v1/portfolios/1/target-weights";
        for (String message : List.of("targets must not be empty", "invalid key", "duplicate key HS1",
                "weight out of range for HS1", "weights must sum to 1")) {
            doThrow(new PortfolioRuleViolationException(message)).when(service).putTargetWeights(eq(1L), anyList());

            expectStandardError(putJson(url, "{\"targets\":[]}").andExpect(status().isUnprocessableEntity()),
                    422, "Unprocessable Entity", message, url);
        }
    }

    @Test
    void putTargetWeightsPassesAnExplicitlyEmptyListToTheUseCase() throws Exception {
        doThrow(new PortfolioRuleViolationException("targets must not be empty")).when(service)
                .putTargetWeights(eq(1L), argThat(List::isEmpty));

        putJson("/api/v1/portfolios/1/target-weights", "{\"targets\":[]}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("targets must not be empty"));
    }

    @Test
    void putTargetWeightsOfAnUnknownPortfolioIs404() throws Exception {
        when(service.putTargetWeights(eq(9L), anyList())).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(putJson("/api/v1/portfolios/9/target-weights",
                        "{\"targets\":[{\"key\":\"CASH\",\"weight\":1}]}").andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/portfolios/9/target-weights");
    }

    @Test
    void putTargetWeightsRejectsMalformedAndMissingBodies() throws Exception {
        String url = "/api/v1/portfolios/1/target-weights";

        putJson(url, "{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("targets is required"));
        putJson(url, "{\"targets\":\"x\"}").andExpect(status().isBadRequest());
        putJson(url, "{\"targets\":[{\"key\":\"HS1\",\"weight\":\"abc\"}]}").andExpect(status().isBadRequest());
        putJson(url, "not json").andExpect(status().isBadRequest());
        mockMvc.perform(put(url).contentType(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    // ---------------------------------------------------------------- rebalance suggestions

    @Test
    void rebalanceSuggestionsMatchFixtureAndKeepTheCashRowNull() throws Exception {
        when(service.rebalance(eq(1L), argThat(v -> v.compareTo(d("5")) == 0))).thenReturn(rebalanceResult());

        String json = body("/api/v1/portfolios/1/rebalance-suggestions");

        ContractFixtures.assertSameShape("redesign-rebalance-suggestions.json", json);
        mockMvc.perform(get("/api/v1/portfolios/1/rebalance-suggestions"))
                .andExpect(jsonPath("$.thresholdPp").value(5))
                .andExpect(jsonPath("$.items[0].direction").value("REDUCE"))
                .andExpect(jsonPath("$.items[0].notionalToClose").value(-240))
                .andExpect(jsonPath("$.items[2].direction").value("NONE"))
                .andExpect(jsonPath("$.items[2].notionalToClose").value((Object) null))
                .andExpect(jsonPath("$.items[3].key").value("CASH"))
                .andExpect(jsonPath("$.items[3].target").value(0.05))
                .andExpect(jsonPath("$.items[3].current").value((Object) null))
                .andExpect(jsonPath("$.items[3].gapPp").value((Object) null))
                .andExpect(jsonPath("$.items[3].direction").value((Object) null));
    }

    @Test
    void rebalanceSuggestionsPassTheThreshold() throws Exception {
        when(service.rebalance(eq(1L), any())).thenReturn(rebalanceResult());

        mockMvc.perform(get("/api/v1/portfolios/1/rebalance-suggestions?thresholdPp=2.5")).andExpect(status().isOk());

        ArgumentCaptor<BigDecimal> threshold = ArgumentCaptor.forClass(BigDecimal.class);
        verify(service).rebalance(eq(1L), threshold.capture());
        assertThat(threshold.getValue()).isEqualByComparingTo("2.5");
    }

    @Test
    void rebalanceSuggestionsRejectAnOutOfRangeOrMalformedThreshold() throws Exception {
        doThrow(new IllegalArgumentException("thresholdPp must be greater than 0 and at most 100")).when(service)
                .rebalance(anyLong(), argThat(v -> v.signum() <= 0 || v.compareTo(d("100")) > 0));

        expectStandardError(mockMvc.perform(get("/api/v1/portfolios/1/rebalance-suggestions?thresholdPp=0"))
                        .andExpect(status().isBadRequest()),
                400, "Bad Request", "thresholdPp must be greater than 0 and at most 100",
                "/api/v1/portfolios/1/rebalance-suggestions");
        mockMvc.perform(get("/api/v1/portfolios/1/rebalance-suggestions?thresholdPp=101"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/portfolios/1/rebalance-suggestions?thresholdPp=abc"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rebalanceSuggestionsOfAnUnknownPortfolioIs404() throws Exception {
        when(service.rebalance(eq(9L), any())).thenThrow(new NoSuchElementException(UNKNOWN));

        expectStandardError(mockMvc.perform(get("/api/v1/portfolios/9/rebalance-suggestions"))
                        .andExpect(status().isNotFound()),
                404, "Not Found", UNKNOWN, "/api/v1/portfolios/9/rebalance-suggestions");
    }

    // ---------------------------------------------------------------- route coexistence

    @Test
    void newRoutesDoNotCollideWithTheS1AndManagementRoutes() throws Exception {
        when(analyticsService.overview(any(), any(), any(), anyInt(), anyInt())).thenReturn(new OverviewResult(
                AnalyticsStatus.EMPTY, AS_OF, null, List.of(), 0, List.of(),
                new OverviewResult.Aggregate(0, null, null, null, 0)));
        when(portfolioPort.findByUserId("default")).thenReturn(List.of());
        when(service.upcomingStopLevels(true, 8)).thenReturn(stopLevelsResult("TRY"));

        mockMvc.perform(get("/api/v1/portfolios/overview"))
                .andExpect(jsonPath("$.status").value("EMPTY"))
                .andExpect(jsonPath("$.aggregate.criticalRiskCount").value(0));
        mockMvc.perform(get("/api/v1/portfolios")).andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
        mockMvc.perform(get("/api/v1/stop-levels/upcoming")).andExpect(status().isOk());
        verify(portfolioPort).findByUserId("default");
    }
}

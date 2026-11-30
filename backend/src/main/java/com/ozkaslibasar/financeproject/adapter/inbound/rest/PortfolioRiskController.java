package com.ozkaslibasar.financeproject.adapter.inbound.rest;

import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk.RebalanceSuggestionsResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk.RiskAlertsResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk.StopLevelResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk.StopLevelsRequest;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk.StopLevelsResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk.TargetWeightsRequest;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk.TargetWeightsResponse;
import com.ozkaslibasar.financeproject.domain.model.risk.AlertSeverity;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeight;
import com.ozkaslibasar.financeproject.domain.service.PortfolioRiskService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Supplier;

/**
 * Redesign S2 stop levels, risk alerts, target weights and rebalance suggestions. Thin adapter: parameter parsing,
 * 404 mapping and DTO mapping only. Bounds validation and every rule live in {@link PortfolioRiskService}; a broken
 * rule ({@code PortfolioRuleViolationException}) becomes 422 in {@link GlobalExceptionHandler}.
 */
@Tag(name = "Risk and stops", description = "Stop levels, risk alerts, target weights and rebalance suggestions")
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class PortfolioRiskController {

    private final PortfolioRiskService service;

    @GetMapping("/portfolios/{portfolioId}/stop-levels")
    public StopLevelsResponse stopLevels(@PathVariable long portfolioId) {
        return notFoundAs404(() -> StopLevelsResponse.from(service.stopLevels(portfolioId)));
    }

    @PutMapping("/portfolios/{portfolioId}/positions/{symbol}/stop-levels")
    public StopLevelResponse putStopLevels(@PathVariable long portfolioId, @PathVariable String symbol,
                                           @RequestBody StopLevelsRequest request) {
        return notFoundAs404(() -> StopLevelResponse.from(
                service.putStopLevel(portfolioId, symbol, request.stopLoss(), request.takeProfit())));
    }

    @DeleteMapping("/portfolios/{portfolioId}/positions/{symbol}/stop-levels")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteStopLevels(@PathVariable long portfolioId, @PathVariable String symbol) {
        notFoundAs404(() -> {
            service.deleteStopLevel(portfolioId, symbol);
            return null;
        });
    }

    @GetMapping("/stop-levels/upcoming")
    public StopLevelsResponse upcomingStopLevels(@RequestParam(defaultValue = "true") boolean pinned,
                                                 @RequestParam(defaultValue = "8") int limit) {
        return StopLevelsResponse.from(service.upcomingStopLevels(pinned, limit));
    }

    @GetMapping("/portfolios/{portfolioId}/risk-alerts")
    public RiskAlertsResponse riskAlerts(@PathVariable long portfolioId,
                                         @RequestParam(required = false) AlertSeverity severity) {
        return notFoundAs404(() -> RiskAlertsResponse.from(service.riskAlerts(portfolioId, severity)));
    }

    @GetMapping("/portfolios/{portfolioId}/target-weights")
    public TargetWeightsResponse targetWeights(@PathVariable long portfolioId) {
        return notFoundAs404(() -> TargetWeightsResponse.from(service.targetWeights(portfolioId)));
    }

    @PutMapping("/portfolios/{portfolioId}/target-weights")
    public TargetWeightsResponse putTargetWeights(@PathVariable long portfolioId,
                                                  @RequestBody TargetWeightsRequest request) {
        if (request.targets() == null) {
            throw new IllegalArgumentException("targets is required");
        }
        List<TargetWeight> targets = request.targets().stream()
                .map(t -> t == null ? null : new TargetWeight(t.key(), t.weight()))
                .toList();
        return notFoundAs404(() -> TargetWeightsResponse.from(service.putTargetWeights(portfolioId, targets)));
    }

    @GetMapping("/portfolios/{portfolioId}/rebalance-suggestions")
    public RebalanceSuggestionsResponse rebalanceSuggestions(@PathVariable long portfolioId,
                                                             @RequestParam(defaultValue = "5") BigDecimal thresholdPp) {
        return notFoundAs404(() -> RebalanceSuggestionsResponse.from(service.rebalance(portfolioId, thresholdPp)));
    }

    private static <T> T notFoundAs404(Supplier<T> call) {
        try {
            return call.get();
        } catch (NoSuchElementException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
    }
}

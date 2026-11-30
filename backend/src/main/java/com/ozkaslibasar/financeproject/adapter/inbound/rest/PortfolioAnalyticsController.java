package com.ozkaslibasar.financeproject.adapter.inbound.rest;

import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.AllocationResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.CompositionHistoryResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.GainsResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.HoldingsAnalysisResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.MonthlyReturnsResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.PinRequest;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.PinResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.PortfolioOverviewResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics.PortfolioSummaryResponse;
import com.ozkaslibasar.financeproject.domain.model.analytics.AllocationBy;
import com.ozkaslibasar.financeproject.domain.model.analytics.HoldingsSort;
import com.ozkaslibasar.financeproject.domain.model.analytics.MarketScope;
import com.ozkaslibasar.financeproject.domain.model.analytics.RiskLevelFilter;
import com.ozkaslibasar.financeproject.domain.service.PortfolioAnalyticsService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.NoSuchElementException;
import java.util.function.Supplier;

/**
 * Redesign S1 portfolio analytics. Thin adapter: parameter parsing, 404 mapping and DTO mapping only; bounds
 * validation and all calculation live in {@link PortfolioAnalyticsService}.
 */
@Tag(name = "Portfolio analytics", description = "Portfolio overview, KPIs, allocation, gains and history")
@RestController
@RequestMapping("/api/v1/portfolios")
@RequiredArgsConstructor
public class PortfolioAnalyticsController {

    private final PortfolioAnalyticsService service;

    @GetMapping("/overview")
    public PortfolioOverviewResponse overview(
            @RequestParam(defaultValue = "ALL") MarketScope market,
            @RequestParam(required = false) Boolean pinned,
            @RequestParam(required = false) RiskLevelFilter riskLevel,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return PortfolioOverviewResponse.from(service.overview(market, pinned, riskLevel, limit, offset));
    }

    @PutMapping("/{portfolioId}/pin")
    public PinResponse pin(@PathVariable long portfolioId, @RequestBody PinRequest request) {
        if (request.pinned() == null) {
            throw new IllegalArgumentException("pinned is required");
        }
        return notFoundAs404(() -> PinResponse.from(service.setPinned(portfolioId, request.pinned())));
    }

    @GetMapping("/{portfolioId}/summary")
    public PortfolioSummaryResponse summary(@PathVariable long portfolioId) {
        return notFoundAs404(() -> PortfolioSummaryResponse.from(portfolioId, service.summary(portfolioId)));
    }

    @GetMapping("/{portfolioId}/allocation")
    public AllocationResponse allocation(@PathVariable long portfolioId,
                                         @RequestParam(required = false) AllocationBy by) {
        if (by == null) {
            throw new IllegalArgumentException("by is required: HOLDING or SECTOR");
        }
        return notFoundAs404(() -> AllocationResponse.from(service.allocation(portfolioId, by)));
    }

    @GetMapping("/{portfolioId}/gains")
    public GainsResponse gains(@PathVariable long portfolioId) {
        return notFoundAs404(() -> GainsResponse.from(service.gains(portfolioId)));
    }

    @GetMapping("/{portfolioId}/monthly-returns")
    public MonthlyReturnsResponse monthlyReturns(@PathVariable long portfolioId,
                                                 @RequestParam(defaultValue = "12") int months) {
        return notFoundAs404(() -> MonthlyReturnsResponse.from(service.monthlyReturns(portfolioId, months)));
    }

    @GetMapping("/{portfolioId}/holdings/analysis")
    public HoldingsAnalysisResponse holdingsAnalysis(@PathVariable long portfolioId,
                                                     @RequestParam(defaultValue = "WEIGHT") HoldingsSort sort) {
        return notFoundAs404(() -> HoldingsAnalysisResponse.from(service.holdingsAnalysis(portfolioId, sort)));
    }

    @GetMapping("/{portfolioId}/composition-history")
    public CompositionHistoryResponse compositionHistory(@PathVariable long portfolioId,
                                                         @RequestParam(defaultValue = "6") int months,
                                                         @RequestParam(defaultValue = "5") int top) {
        return notFoundAs404(() -> CompositionHistoryResponse.from(
                service.compositionHistory(portfolioId, months, top)));
    }

    private static <T> T notFoundAs404(Supplier<T> call) {
        try {
            return call.get();
        } catch (NoSuchElementException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
    }
}

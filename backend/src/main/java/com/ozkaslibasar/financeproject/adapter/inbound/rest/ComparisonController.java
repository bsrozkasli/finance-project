package com.ozkaslibasar.financeproject.adapter.inbound.rest;

import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison.BenchmarksResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison.ComparisonMetricsResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison.CorrelationMatrixResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison.ReturnsHeatmapResponse;
import com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.comparison.RiskReturnResponse;
import com.ozkaslibasar.financeproject.domain.service.ComparisonService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.NoSuchElementException;
import java.util.function.Supplier;

/**
 * Redesign S3 comparison, returns heatmap and benchmark list. Thin adapter: it hands the raw query strings to
 * {@link ComparisonService}, which parses and validates them ({@code IllegalArgumentException} becomes 400 in
 * {@link GlobalExceptionHandler}), maps an unknown portfolio to 404 and maps the result to its DTO. The
 * {@code /comparison/...} paths do not overlap the legacy {@code /portfolio/performance/comparison}.
 */
@Tag(name = "Comparison", description = "Comparison metrics, correlation matrix, risk and return, returns heatmap and benchmarks")
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class ComparisonController {

    private final ComparisonService service;

    @GetMapping("/benchmarks")
    public BenchmarksResponse benchmarks() {
        return BenchmarksResponse.from(service.benchmarks());
    }

    @GetMapping("/returns/heatmap")
    public ReturnsHeatmapResponse heatmap(@RequestParam String refs,
                                          @RequestParam(required = false) String windows) {
        return notFoundAs404(() -> ReturnsHeatmapResponse.from(service.heatmap(refs, windows)));
    }

    @GetMapping("/comparison/metrics")
    public ComparisonMetricsResponse metrics(@RequestParam String a, @RequestParam String b,
                                             @RequestParam(required = false) String period) {
        return notFoundAs404(() -> ComparisonMetricsResponse.from(service.metrics(a, b, period)));
    }

    @GetMapping("/comparison/correlation-matrix")
    public CorrelationMatrixResponse correlationMatrix(@RequestParam String refs) {
        return notFoundAs404(() -> CorrelationMatrixResponse.from(service.correlationMatrix(refs)));
    }

    @GetMapping("/comparison/risk-return")
    public RiskReturnResponse riskReturn(@RequestParam String refs, @RequestParam(required = false) String period) {
        return notFoundAs404(() -> RiskReturnResponse.from(service.riskReturn(refs, period)));
    }

    private static <T> T notFoundAs404(Supplier<T> call) {
        try {
            return call.get();
        } catch (NoSuchElementException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
    }
}

package com.ozkaslibasar.financeproject.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.comparison.ComparisonMetricsResult;
import com.ozkaslibasar.financeproject.domain.model.comparison.RiskFreeRate;
import com.ozkaslibasar.financeproject.domain.port.outbound.AssetMetadataPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioLedgerLockPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;
import com.ozkaslibasar.financeproject.domain.service.ComparisonService;
import com.ozkaslibasar.financeproject.domain.service.PortfolioAnalyticsCalculator;
import com.ozkaslibasar.financeproject.domain.service.PortfolioLedgerService;
import com.ozkaslibasar.financeproject.domain.service.PortfolioSnapshotReader;
import com.ozkaslibasar.financeproject.domain.service.PriceRefreshService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Binding and validation of {@code comparison.risk-free.*} and the risk-free map the use case receives. */
class ComparisonPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Enabled.class);

    @EnableConfigurationProperties(ComparisonProperties.class)
    static class Enabled {
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    @Test
    void withoutSettingsThereAreNoRates() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ComparisonProperties.class).riskFreeRates()).isEmpty();
        });
    }

    @Test
    void ratesBindWithUpperCaseKeys() {
        runner.withPropertyValues(
                "comparison.risk-free.try.rate=0.40",
                "comparison.risk-free.try.source=CBRT one-week repo rate",
                "comparison.risk-free.USD.rate=0.0425",
                "comparison.risk-free.USD.source=US 3-month Treasury bill").run(context -> {
            assertThat(context).hasNotFailed();
            Map<String, RiskFreeRate> rates = context.getBean(ComparisonProperties.class).riskFreeRates();
            assertThat(rates).containsOnlyKeys("TRY", "USD");
            assertThat(rates.get("TRY").annualRate()).isEqualByComparingTo("0.40");
            assertThat(rates.get("TRY").source()).isEqualTo("CBRT one-week repo rate");
            assertThat(rates.get("USD").annualRate()).isEqualByComparingTo("0.0425");
            assertThat(rates.get("USD").source()).isEqualTo("US 3-month Treasury bill");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "-1", "0", "0.9999"})
    void ratesOnTheBoundariesOfTheRangeAreAccepted(String rate) {
        runner.withPropertyValues("comparison.risk-free.TRY.rate=" + rate, "comparison.risk-free.TRY.source=test")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ComparisonProperties.class).riskFreeRates().get("TRY").annualRate())
                            .isEqualByComparingTo(rate);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.5", "-1.5", "1.0001", "-1.0001", "40"})
    void aRateOutsideMinusOneToOneFailsStartup(String rate) {
        runner.withPropertyValues("comparison.risk-free.TRY.rate=" + rate, "comparison.risk-free.TRY.source=test")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class);
                    assertThat(rootMessage(context.getStartupFailure()))
                            .contains("comparison.risk-free.TRY.rate", "between -1 and 1");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void aBlankSourceFailsStartup(String source) {
        runner.withPropertyValues("comparison.risk-free.TRY.rate=0.4", "comparison.risk-free.TRY.source=" + source)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class);
                    assertThat(rootMessage(context.getStartupFailure()))
                            .contains("comparison.risk-free.TRY.source", "must not be blank");
                });
    }

    @Test
    void aMissingSourceOrRateFailsStartup() {
        runner.withPropertyValues("comparison.risk-free.TRY.rate=0.4").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class);
        });
        runner.withPropertyValues("comparison.risk-free.TRY.source=test").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class);
            assertThat(rootMessage(context.getStartupFailure())).contains("comparison.risk-free.TRY.rate");
        });
    }

    @Test
    void currencyKeysThatDifferOnlyInCaseAreRejectedInsteadOfOneSilentlyWinning() {
        Map<String, ComparisonProperties.RiskFree> rates = new LinkedHashMap<>();
        rates.put("try", new ComparisonProperties.RiskFree(bd("0.40"), "a"));
        rates.put("TRY", new ComparisonProperties.RiskFree(bd("0.30"), "b"));

        assertThatThrownBy(() -> new ComparisonProperties(rates))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TRY");
    }

    /** The bean method maps the bound settings to the domain map; a TRY rate reaches the metrics response. */
    @Test
    void domainConfigPassesTheConfiguredRatesToTheUseCase() {
        ComparisonProperties properties = new ComparisonProperties(
                Map.of("try", new ComparisonProperties.RiskFree(bd("0.40"), "CBRT one-week repo rate")));
        PortfolioPort portfolioPort = mock(PortfolioPort.class);
        PortfolioTransactionPort transactionPort = mock(PortfolioTransactionPort.class);
        when(portfolioPort.findByIdAndUserId(1L, "default"))
                .thenReturn(Optional.of(new Portfolio(1L, "default", "Main", "TRY", null, false, null, null)));
        when(transactionPort.findByPortfolioIdAndUserId(anyLong(), anyString())).thenReturn(List.of());
        PortfolioLedgerService ledger =
                new PortfolioLedgerService(mock(PortfolioTransactionPort.class), mock(PortfolioLedgerLockPort.class));
        PortfolioAnalyticsCalculator analytics = new PortfolioAnalyticsCalculator(ledger);
        PortfolioSnapshotReader reader = new PortfolioSnapshotReader(transactionPort, mock(AssetMetadataPort.class),
                mock(PriceRefreshService.class), ledger, analytics);
        DomainConfig config = new DomainConfig();

        ComparisonService service = config.comparisonService(portfolioPort, transactionPort, reader, analytics,
                config.comparisonCalculator(), properties,
                Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC));
        ComparisonMetricsResult result = service.metrics("PORTFOLIO:1", "PORTFOLIO:1", "1M");

        assertThat(result.currency()).isEqualTo("TRY");
        assertThat(result.riskFreeRate()).isEqualByComparingTo("0.40");
        assertThat(result.riskFreeSource()).isEqualTo("CBRT one-week repo rate");
    }

    private static String rootMessage(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage();
    }
}

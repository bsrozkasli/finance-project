package com.ozkaslibasar.financeproject.adapter.outbound.persistence;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.risk.StoredStopLevel;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.StopLevelPort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Stop level round trip against real PostgreSQL (upsert, null clearing, check constraints, cascade). */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class StopLevelRepositoryAdapterTest {

    private static final String USER = "stop-adapter-user";

    @Autowired
    private StopLevelPort stops;
    @Autowired
    private PortfolioPort portfolios;

    private final List<Long> created = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (Long id : created) {
            portfolios.deleteByIdAndUserId(id, USER);
        }
    }

    private Long create(String name) {
        LocalDateTime now = LocalDateTime.now();
        Portfolio saved = portfolios.save(new Portfolio(null, USER, name, "USD", null, false, now, now));
        created.add(saved.id());
        return saved.id();
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static void assertLevel(StoredStopLevel actual, long portfolioId, String symbol,
                                    String stopLoss, String takeProfit) {
        assertThat(actual.portfolioId()).isEqualTo(portfolioId);
        assertThat(actual.symbol()).isEqualTo(symbol);
        if (stopLoss == null) {
            assertThat(actual.stopLoss()).isNull();
        } else {
            assertThat(actual.stopLoss()).isEqualByComparingTo(stopLoss);
        }
        if (takeProfit == null) {
            assertThat(actual.takeProfit()).isNull();
        } else {
            assertThat(actual.takeProfit()).isEqualByComparingTo(takeProfit);
        }
    }

    @Test
    void upsertThenReadReturnsTheStoredLevels() {
        Long id = create("Stops A");
        assertThat(stops.findByPortfolioId(id)).isEmpty();

        stops.upsert(new StoredStopLevel(id, "AAPL", bd("150.25"), bd("210.5")));

        List<StoredStopLevel> found = stops.findByPortfolioId(id);
        assertThat(found).hasSize(1);
        assertLevel(found.get(0), id, "AAPL", "150.25", "210.5");
    }

    @Test
    void upsertAgainReplacesBothColumnsAndNullClearsAColumn() {
        Long id = create("Stops B");
        stops.upsert(new StoredStopLevel(id, "MSFT", bd("100"), bd("200")));

        stops.upsert(new StoredStopLevel(id, "MSFT", bd("110"), null));
        List<StoredStopLevel> afterFirst = stops.findByPortfolioId(id);
        assertThat(afterFirst).hasSize(1);
        assertLevel(afterFirst.get(0), id, "MSFT", "110", null);

        stops.upsert(new StoredStopLevel(id, "MSFT", null, bd("220")));
        List<StoredStopLevel> afterSecond = stops.findByPortfolioId(id);
        assertThat(afterSecond).hasSize(1);
        assertLevel(afterSecond.get(0), id, "MSFT", null, "220");
    }

    @Test
    void deleteIsIdempotent() {
        Long id = create("Stops C");
        stops.upsert(new StoredStopLevel(id, "NVDA", bd("90"), null));
        stops.upsert(new StoredStopLevel(id, "AMD", bd("80"), null));

        stops.delete(id, "NVDA");
        assertThat(stops.findByPortfolioId(id)).extracting(StoredStopLevel::symbol).containsExactly("AMD");

        stops.delete(id, "NVDA");
        stops.delete(id, "NEVERSTORED");
        assertThat(stops.findByPortfolioId(id)).extracting(StoredStopLevel::symbol).containsExactly("AMD");
    }

    @Test
    void findByPortfolioIdsGroupsAcrossPortfoliosAndIgnoresOthers() {
        Long first = create("Stops D1");
        Long second = create("Stops D2");
        Long third = create("Stops D3");
        stops.upsert(new StoredStopLevel(first, "AAPL", bd("10"), null));
        stops.upsert(new StoredStopLevel(second, "AAPL", null, bd("30")));
        stops.upsert(new StoredStopLevel(second, "TSLA", bd("5"), bd("9")));
        stops.upsert(new StoredStopLevel(third, "IBM", bd("1"), null));

        List<StoredStopLevel> found = stops.findByPortfolioIds(Set.of(first, second));

        assertThat(found).hasSize(3);
        assertThat(found).extracting(StoredStopLevel::portfolioId).containsOnly(first, second);
        assertThat(found).extracting(level -> level.portfolioId() + ":" + level.symbol())
                .containsExactlyInAnyOrder(first + ":AAPL", second + ":AAPL", second + ":TSLA");
    }

    @Test
    void findByPortfolioIdsWithEmptyInputReturnsEmptyList() {
        assertThat(stops.findByPortfolioIds(Set.of())).isEmpty();
    }

    @Test
    void databaseRejectsNonPositiveAndEmptyLevels() {
        Long id = create("Stops E");

        assertThatThrownBy(() -> stops.upsert(new StoredStopLevel(id, "ZERO", BigDecimal.ZERO, null)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> stops.upsert(new StoredStopLevel(id, "NEG", null, bd("-1"))))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> stops.upsert(new StoredStopLevel(id, "NONE", null, null)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(stops.findByPortfolioId(id)).isEmpty();
    }

    @Test
    void stopLevelsCascadeWhenThePortfolioIsDeleted() {
        Long id = create("Stops F");
        stops.upsert(new StoredStopLevel(id, "AAPL", bd("10"), null));
        assertThat(stops.findByPortfolioId(id)).hasSize(1);

        portfolios.deleteByIdAndUserId(id, USER);
        created.remove(id);

        assertThat(stops.findByPortfolioId(id)).isEmpty();
    }
}

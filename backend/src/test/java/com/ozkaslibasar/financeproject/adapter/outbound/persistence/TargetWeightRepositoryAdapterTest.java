package com.ozkaslibasar.financeproject.adapter.outbound.persistence;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeight;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.TargetWeightPort;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Target weight replace semantics against real PostgreSQL (atomic replace, ordering, range check, cascade). */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class TargetWeightRepositoryAdapterTest {

    private static final String USER = "target-adapter-user";

    @Autowired
    private TargetWeightPort targets;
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

    private static TargetWeight weight(String key, String value) {
        return new TargetWeight(key, new BigDecimal(value));
    }

    private static List<String> keyWeightPairs(List<TargetWeight> found) {
        return found.stream().map(target -> target.key() + "=" + target.weight().toPlainString()).toList();
    }

    @Test
    void findOnAPortfolioWithoutTargetsIsEmpty() {
        Long id = create("Targets A");
        assertThat(targets.findByPortfolioId(id)).isEmpty();
    }

    @Test
    void replaceTwiceKeepsOnlyTheSecondSet() {
        Long id = create("Targets B");
        targets.replace(id, List.of(weight("AAPL", "0.5"), weight("MSFT", "0.3"), weight("CASH", "0.2")));
        assertThat(targets.findByPortfolioId(id)).hasSize(3);

        targets.replace(id, List.of(weight("NVDA", "0.75"), weight("CASH", "0.25")));

        List<TargetWeight> found = targets.findByPortfolioId(id);
        assertThat(found).extracting(TargetWeight::key).containsExactly("CASH", "NVDA");
        assertThat(keyWeightPairs(found)).containsExactly("CASH=0.250000", "NVDA=0.750000");
    }

    @Test
    void targetsAreOrderedByKey() {
        Long id = create("Targets C");
        targets.replace(id, List.of(weight("MSFT", "0.4"), weight("AAPL", "0.4"), weight("CASH", "0.2")));

        assertThat(targets.findByPortfolioId(id)).extracting(TargetWeight::key)
                .containsExactly("AAPL", "CASH", "MSFT");
    }

    @Test
    void replaceWithTheBoundaryWeightsZeroAndOneIsAccepted() {
        Long id = create("Targets D");
        targets.replace(id, List.of(weight("AAPL", "1"), weight("MSFT", "0")));

        assertThat(keyWeightPairs(targets.findByPortfolioId(id)))
                .containsExactly("AAPL=1.000000", "MSFT=0.000000");
    }

    @Test
    void databaseRejectsWeightsOutsideZeroToOneAndKeepsThePreviousSetAtomically() {
        Long id = create("Targets E");
        targets.replace(id, List.of(weight("AAPL", "0.6"), weight("CASH", "0.4")));

        assertThatThrownBy(() -> targets.replace(id, List.of(weight("MSFT", "0.5"), weight("TSLA", "1.5"))))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(keyWeightPairs(targets.findByPortfolioId(id)))
                .containsExactly("AAPL=0.600000", "CASH=0.400000");
    }

    @Test
    void targetsCascadeWhenThePortfolioIsDeleted() {
        Long id = create("Targets F");
        targets.replace(id, List.of(weight("AAPL", "1")));
        assertThat(targets.findByPortfolioId(id)).hasSize(1);

        portfolios.deleteByIdAndUserId(id, USER);
        created.remove(id);

        assertThat(targets.findByPortfolioId(id)).isEmpty();
    }
}

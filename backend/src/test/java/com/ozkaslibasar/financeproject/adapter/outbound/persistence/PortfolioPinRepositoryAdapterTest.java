package com.ozkaslibasar.financeproject.adapter.outbound.persistence;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPinPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Pin flag round trip against real PostgreSQL (column default, user scoping). */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class PortfolioPinRepositoryAdapterTest {

    private static final String USER = "pin-adapter-user";
    private static final String OTHER = "pin-adapter-other";

    @Autowired
    private PortfolioPinPort pins;
    @Autowired
    private PortfolioPort portfolios;

    private final List<Long[]> created = new ArrayList<>();
    private final List<String> owners = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (int i = 0; i < created.size(); i++) {
            portfolios.deleteByIdAndUserId(created.get(i)[0], owners.get(i));
        }
    }

    private Long create(String user, String name) {
        LocalDateTime now = LocalDateTime.now();
        Portfolio saved = portfolios.save(new Portfolio(null, user, name, "USD", null, false, now, now));
        created.add(new Long[]{saved.id()});
        owners.add(user);
        return saved.id();
    }

    @Test
    void newPortfolioIsNotPinnedAndPinThenUnpinRoundTrips() {
        Long id = create(USER, "Pin A");
        assertThat(pins.findPinnedIds(USER)).doesNotContain(id);

        assertThat(pins.setPinned(id, USER, true)).isTrue();
        assertThat(pins.setPinned(id, USER, true)).isTrue();
        assertThat(pins.findPinnedIds(USER)).containsExactly(id);

        assertThat(pins.setPinned(id, USER, false)).isTrue();
        assertThat(pins.findPinnedIds(USER)).isEmpty();
    }

    @Test
    void unknownPortfolioReturnsFalseAndChangesNothing() {
        Long id = create(USER, "Pin B");
        assertThat(pins.setPinned(Long.MAX_VALUE, USER, true)).isFalse();
        assertThat(pins.findPinnedIds(USER)).doesNotContain(id).isEmpty();
    }

    @Test
    void anotherUsersPortfolioReturnsFalseAndStaysUnpinned() {
        Long id = create(OTHER, "Pin C");
        assertThat(pins.setPinned(id, USER, true)).isFalse();
        assertThat(pins.findPinnedIds(OTHER)).isEmpty();
        assertThat(pins.findPinnedIds(USER)).isEmpty();
    }
}

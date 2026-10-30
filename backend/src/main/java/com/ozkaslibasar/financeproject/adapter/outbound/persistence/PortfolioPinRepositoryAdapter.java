package com.ozkaslibasar.financeproject.adapter.outbound.persistence;

import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioPinPort;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.Set;

/** Pin state lives in its own column so the shared portfolio entity and domain record stay untouched. */
@Component
@RequiredArgsConstructor
public class PortfolioPinRepositoryAdapter implements PortfolioPinPort {

    private final JdbcTemplate jdbc;

    @Override
    @Transactional(readOnly = true)
    public Set<Long> findPinnedIds(String userId) {
        return new HashSet<>(jdbc.queryForList(
                "SELECT id FROM portfolios WHERE user_id = ? AND pinned = TRUE", Long.class, userId));
    }

    @Override
    @Transactional
    public boolean setPinned(Long portfolioId, String userId, boolean pinned) {
        return jdbc.update("UPDATE portfolios SET pinned = ? WHERE id = ? AND user_id = ?",
                pinned, portfolioId, userId) > 0;
    }
}

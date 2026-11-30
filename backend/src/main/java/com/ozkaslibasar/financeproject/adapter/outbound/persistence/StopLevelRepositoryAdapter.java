package com.ozkaslibasar.financeproject.adapter.outbound.persistence;

import com.ozkaslibasar.financeproject.domain.model.risk.StoredStopLevel;
import com.ozkaslibasar.financeproject.domain.port.outbound.StopLevelPort;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Stop and take-profit levels live in their own table so the shared portfolio entity and domain record stay
 * untouched. One row per (portfolio, symbol); the schema enforces positive levels and at least one level.
 */
@Component
@RequiredArgsConstructor
public class StopLevelRepositoryAdapter implements StopLevelPort {

    private static final String SELECT = "SELECT portfolio_id, symbol, stop_loss, take_profit FROM portfolio_stop_levels";

    private static final RowMapper<StoredStopLevel> MAPPER = (rs, rowNum) -> new StoredStopLevel(
            rs.getLong("portfolio_id"),
            rs.getString("symbol"),
            rs.getBigDecimal("stop_loss"),
            rs.getBigDecimal("take_profit"));

    private final JdbcTemplate jdbc;

    @Override
    @Transactional(readOnly = true)
    public List<StoredStopLevel> findByPortfolioId(long portfolioId) {
        return jdbc.query(SELECT + " WHERE portfolio_id = ? ORDER BY symbol", MAPPER, portfolioId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StoredStopLevel> findByPortfolioIds(Collection<Long> portfolioIds) {
        if (portfolioIds == null || portfolioIds.isEmpty()) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>(portfolioIds);
        String placeholders = String.join(", ", Collections.nCopies(ids.size(), "?"));
        return jdbc.query(SELECT + " WHERE portfolio_id IN (" + placeholders + ") ORDER BY portfolio_id, symbol",
                MAPPER, ids.toArray());
    }

    @Override
    @Transactional
    public void upsert(StoredStopLevel level) {
        jdbc.update("""
                INSERT INTO portfolio_stop_levels (portfolio_id, symbol, stop_loss, take_profit, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (portfolio_id, symbol) DO UPDATE
                SET stop_loss = EXCLUDED.stop_loss,
                    take_profit = EXCLUDED.take_profit,
                    updated_at = CURRENT_TIMESTAMP
                """, level.portfolioId(), normalize(level.symbol()), level.stopLoss(), level.takeProfit());
    }

    @Override
    @Transactional
    public void delete(long portfolioId, String symbol) {
        jdbc.update("DELETE FROM portfolio_stop_levels WHERE portfolio_id = ? AND symbol = ?",
                portfolioId, normalize(symbol));
    }

    private static String normalize(String symbol) {
        return symbol == null ? null : symbol.trim().toUpperCase(Locale.ROOT);
    }
}

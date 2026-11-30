package com.ozkaslibasar.financeproject.adapter.outbound.persistence;

import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeight;
import com.ozkaslibasar.financeproject.domain.port.outbound.TargetWeightPort;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

/** Target weights per (portfolio, key), where the key is a symbol or CASH; the schema enforces the [0, 1] range. */
@Component
@RequiredArgsConstructor
public class TargetWeightRepositoryAdapter implements TargetWeightPort {

    private final JdbcTemplate jdbc;

    @Override
    @Transactional(readOnly = true)
    public List<TargetWeight> findByPortfolioId(long portfolioId) {
        return jdbc.query("""
                SELECT target_key, weight FROM portfolio_target_weights
                WHERE portfolio_id = ? ORDER BY target_key
                """,
                (rs, rowNum) -> new TargetWeight(rs.getString("target_key"), rs.getBigDecimal("weight")),
                portfolioId);
    }

    /** Delete then insert in one transaction; a rejected row rolls the delete back, so the old set survives. */
    @Override
    @Transactional
    public void replace(long portfolioId, List<TargetWeight> targets) {
        jdbc.update("DELETE FROM portfolio_target_weights WHERE portfolio_id = ?", portfolioId);
        jdbc.batchUpdate("""
                INSERT INTO portfolio_target_weights (portfolio_id, target_key, weight, updated_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP)
                """,
                targets,
                targets.size(),
                (ps, target) -> {
                    ps.setLong(1, portfolioId);
                    ps.setString(2, target.key().trim().toUpperCase(Locale.ROOT));
                    ps.setBigDecimal(3, target.weight());
                });
    }
}

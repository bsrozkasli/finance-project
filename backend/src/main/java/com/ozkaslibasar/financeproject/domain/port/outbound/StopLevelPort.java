package com.ozkaslibasar.financeproject.domain.port.outbound;

import com.ozkaslibasar.financeproject.domain.model.risk.StoredStopLevel;

import java.util.Collection;
import java.util.List;

public interface StopLevelPort {

    /** Stored stop rows of one portfolio. */
    List<StoredStopLevel> findByPortfolioId(long portfolioId);

    /** Stored stop rows of all given portfolios in one query; empty input returns an empty list without a query. */
    List<StoredStopLevel> findByPortfolioIds(Collection<Long> portfolioIds);

    /** Inserts or replaces both level columns of the (portfolio, symbol) row and refreshes its update time. */
    void upsert(StoredStopLevel level);

    /** Removes the (portfolio, symbol) row; a no-op when it is absent. */
    void delete(long portfolioId, String symbol);
}

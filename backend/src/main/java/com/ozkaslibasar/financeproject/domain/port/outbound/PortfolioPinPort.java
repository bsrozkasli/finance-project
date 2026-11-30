package com.ozkaslibasar.financeproject.domain.port.outbound;

import java.util.Set;

public interface PortfolioPinPort {

    /** Ids of the user's pinned portfolios. */
    Set<Long> findPinnedIds(String userId);

    /** Sets the pin flag; returns false when the portfolio does not exist for the user. */
    boolean setPinned(Long portfolioId, String userId, boolean pinned);
}

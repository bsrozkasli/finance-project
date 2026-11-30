package com.ozkaslibasar.financeproject.domain.port.outbound;

import com.ozkaslibasar.financeproject.domain.model.risk.TargetWeight;

import java.util.List;

public interface TargetWeightPort {

    /** Stored targets of one portfolio, ordered by key. */
    List<TargetWeight> findByPortfolioId(long portfolioId);

    /** Replaces all stored targets of the portfolio: delete then insert in one transaction. */
    void replace(long portfolioId, List<TargetWeight> targets);
}

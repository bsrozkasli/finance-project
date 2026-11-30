package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.risk;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelItem;
import com.ozkaslibasar.financeproject.domain.model.risk.StopLevelType;
import com.ozkaslibasar.financeproject.domain.model.risk.StopStatus;

import java.math.BigDecimal;

/**
 * Wire shape of one stop level (OpenAPI {@code StopLevel}), also the body of
 * {@code PUT /portfolios/{portfolioId}/positions/{symbol}/stop-levels}. {@code portfolioName}, {@code type} and
 * {@code status} are optional but never null in the frontend schema; the use case always sets them. A holding
 * without a price keeps {@code price} and {@code distance} as explicit {@code null} with status {@code NA}.
 */
public record StopLevelResponse(
        long portfolioId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String portfolioName,
        String symbol,
        @JsonInclude(JsonInclude.Include.NON_NULL) StopLevelType type,
        BigDecimal price,
        BigDecimal level,
        BigDecimal distance,
        @JsonInclude(JsonInclude.Include.NON_NULL) StopStatus status
) {

    public static StopLevelResponse from(StopLevelItem i) {
        return new StopLevelResponse(i.portfolioId(), i.portfolioName(), i.symbol(), i.type(), i.price(), i.level(),
                i.distance(), i.status());
    }
}

package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

import com.ozkaslibasar.financeproject.domain.model.analytics.PinResult;

/** Wire shape of {@code PUT /portfolios/{portfolioId}/pin}. */
public record PinResponse(long portfolioId, boolean pinned) {

    public static PinResponse from(PinResult r) {
        return new PinResponse(r.portfolioId(), r.pinned());
    }
}

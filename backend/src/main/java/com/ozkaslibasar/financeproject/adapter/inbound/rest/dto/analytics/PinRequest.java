package com.ozkaslibasar.financeproject.adapter.inbound.rest.dto.analytics;

/** Body of {@code PUT /portfolios/{portfolioId}/pin}; {@code pinned} is required. */
public record PinRequest(Boolean pinned) {
}

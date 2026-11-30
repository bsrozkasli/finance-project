package com.ozkaslibasar.financeproject.domain.model.analytics;

/** Display metadata for a symbol; either field may be null when the source has no evidence. */
public record AssetInfo(String name, String sector) {
}

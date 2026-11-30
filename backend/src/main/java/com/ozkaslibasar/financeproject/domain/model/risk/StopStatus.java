package com.ozkaslibasar.financeproject.domain.model.risk;

/** How close a price is to a stored level; {@code NA} means there is no price to compare. */
public enum StopStatus { BREACHED, AT_RISK, NEAR, SAFE, NA }

package com.ozkaslibasar.financeproject.domain.port.outbound;

import com.ozkaslibasar.financeproject.domain.model.EarningsEvent;
import com.ozkaslibasar.financeproject.domain.model.EconomicEvent;
import com.ozkaslibasar.financeproject.domain.model.MacroSnapshot;
import com.ozkaslibasar.financeproject.domain.model.MarketCalendar;
import com.ozkaslibasar.financeproject.domain.model.ProviderFetch;

import java.util.List;
import java.util.Optional;

/** Outbound port for macro and market calendar data served by the data-service. */
public interface MarketCalendarPort {

    Optional<MacroSnapshot> fetchMacroSnapshot();

    MarketCalendar fetchMarketCalendar(List<String> symbols);

    List<EarningsEvent> fetchEarnings(List<String> symbols);

    /**
     * Outcome-returning variant of {@link #fetchEarnings(List)} that keeps a provider failure apart from "no
     * earnings". The default wraps the list method and so can only report OK or EMPTY; adapters that can see
     * the failure override it.
     */
    default ProviderFetch<List<EarningsEvent>> fetchEarningsResult(List<String> symbols) {
        return ProviderFetch.ofList(fetchEarnings(symbols), ProviderFetch.NO_DATA_MESSAGE);
    }

    List<EconomicEvent> fetchEconomicEvents();
}
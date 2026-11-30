package com.ozkaslibasar.financeproject.adapter.outbound.client.dataservice;

import com.ozkaslibasar.financeproject.domain.model.EarningsEvent;
import com.ozkaslibasar.financeproject.domain.model.ProviderFetch;
import com.ozkaslibasar.financeproject.domain.model.ProviderFetch.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** The earnings calendar must report an outage as FAILED, never as "no earnings". Boundary stub only. */
class DataServiceMarketCalendarAdapterTest {

    private static final String BASE = "http://data-service.test";
    private static final String EARNINGS_URL = BASE + "/api/v1/calendar/earnings?symbols=AAPL,MSFT";
    private static final List<String> SYMBOLS = List.of("AAPL", "MSFT");

    private MockRestServiceServer server;
    private DataServiceMarketCalendarAdapter adapter;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        adapter = new DataServiceMarketCalendarAdapter(restTemplate);
        ReflectionTestUtils.setField(adapter, "baseUrl", BASE);
    }

    @Test
    void fetchEarningsResultIsOkWithTheEventsOfASuccessfulResponse() {
        server.expect(requestTo(EARNINGS_URL)).andRespond(withSuccess("""
                [{"symbol":"AAPL","date":"2026-12-07","eps_estimate":1.5,"time":"amc"}]
                """, MediaType.APPLICATION_JSON));

        ProviderFetch<List<EarningsEvent>> result = adapter.fetchEarningsResult(SYMBOLS);

        assertThat(result.outcome()).isEqualTo(Outcome.OK);
        assertThat(result.message()).isNull();
        assertThat(result.data()).singleElement().satisfies(event -> {
            assertThat(event.symbol()).isEqualTo("AAPL");
            assertThat(event.date()).isEqualTo("2026-12-07");
        });
        server.verify();
    }

    @Test
    void fetchEarningsResultIsEmptyForAnEmptyArrayAndForAnEmptyBody() {
        server.expect(requestTo(EARNINGS_URL)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(EARNINGS_URL)).andRespond(withSuccess("", MediaType.APPLICATION_JSON));

        ProviderFetch<?> emptyArray = adapter.fetchEarningsResult(SYMBOLS);
        ProviderFetch<?> emptyBody = adapter.fetchEarningsResult(SYMBOLS);

        assertThat(emptyArray.outcome()).isEqualTo(Outcome.EMPTY);
        assertThat(emptyArray.data()).isNull();
        assertThat(emptyArray.message()).isEqualTo(ProviderFetch.NO_DATA_MESSAGE);
        assertThat(emptyBody.outcome()).isEqualTo(Outcome.EMPTY);
        server.verify();
    }

    @Test
    void fetchEarningsResultIsFailedForAServerErrorATimeoutAndAnUnreadableBody() {
        server.expect(requestTo(EARNINGS_URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        server.expect(requestTo(EARNINGS_URL)).andRespond(withException(new IOException("Connection refused")));
        server.expect(requestTo(EARNINGS_URL)).andRespond(withSuccess("{not json", MediaType.APPLICATION_JSON));

        for (int call = 0; call < 3; call++) {
            ProviderFetch<?> result = adapter.fetchEarningsResult(SYMBOLS);

            assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
            assertThat(result.data()).isNull();
            assertThat(result.message()).isEqualTo("Provider request failed");
            assertThat(result.providerFault()).isTrue();
        }
        server.verify();
    }

    @Test
    void fetchEarningsResultMessageNeverCarriesRawProviderText() {
        server.expect(requestTo(EARNINGS_URL)).andRespond(
                withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("yfinance secret-token-123 stack trace"));

        ProviderFetch<?> result = adapter.fetchEarningsResult(SYMBOLS);

        assertThat(result.message()).doesNotContain("secret-token-123").doesNotContain("yfinance");
    }

    @Test
    void fetchEarningsKeepsReturningAnEmptyListOnFailureForTheCalendarController() {
        server.expect(requestTo(EARNINGS_URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThat(adapter.fetchEarnings(SYMBOLS)).isEmpty();
        server.verify();
    }
}

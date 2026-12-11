package com.marketdata.connectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import com.marketdata.domain.MarketData;
import com.marketdata.MarketDataService;
import com.marketdata.TestServices;
import com.marketdata.prices.SubscriptionRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import tools.jackson.databind.json.JsonMapper;

class WSPricePublishHandlerTest {

    private final MarketDataService service = TestServices.marketDataService(new SubscriptionRegistry(),
            Clock.fixed(Instant.parse("2026-12-09T10:15:31Z"), ZoneOffset.UTC));
    private final WSPricePublishHandler handler =
            new WSPricePublishHandler(service, JsonMapper.builder().build());
    private final WebSocketSession session = mock(WebSocketSession.class);

    @Test
    void storesPriceWithNormalisedSymbolAndUsernameAsVendor() throws Exception {
        when(session.getPrincipal()).thenReturn(() -> "bloomberg");

        send("""
                {"symbol":" ibm ","bid":1.10,"ask":1.30,"last":1.20,"timestamp":"2026-12-09T10:15:30Z"}""");

        assertThat(service.getAll()).singleElement().satisfies(price -> {
            assertThat(price.marketData()).isEqualTo(new MarketData("IBM", new BigDecimal("1.10"),
                    new BigDecimal("1.30"), new BigDecimal("1.20"), Instant.parse("2026-12-09T10:15:30Z")));
            assertThat(price.vendor()).isEqualTo("bloomberg");
            assertThat(price.receivedAt()).isNotNull();
        });
        verify(session, never()).sendMessage(any());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            not json                                      | message is not a valid price
            null                                          | message is not a valid price
            {"symbol":"IBM","bid":"x","ask":3,"last":2}   | message is not a valid price
            {"bid":1,"ask":3,"last":2}                    | symbol is required
            {"symbol":" ","bid":1,"ask":3,"last":2}       | symbol is required
            {"symbol":"IBM","bid":1,"ask":3}              | bid, ask, last and timestamp are required
            {"symbol":"IBM","bid":1,"ask":3,"last":2}     | bid, ask, last and timestamp are required
            `{"symbol":"IBM","bid":1,"ask":3,"last":2,"timestamp":"2026-11-01T00:00:00Z"}` | timestamp is more than 30 days old, so the price has expired
            """)
    void repliesWithErrorAndStoresNothingForInvalidMessage(String payload, String error) throws Exception {
        when(session.getPrincipal()).thenReturn(() -> "bloomberg");

        send(payload);

        verify(session).sendMessage(new TextMessage("{\"error\":\"" + error + "\"}"));
        assertThat(service.getAll()).isEmpty();
    }

    private void send(String payload) throws Exception {
        handler.handleMessage(session, new TextMessage(payload));
    }
}

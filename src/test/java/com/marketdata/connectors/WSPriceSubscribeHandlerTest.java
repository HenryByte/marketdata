package com.marketdata.connectors;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.marketdata.prices.PriceSource;
import com.marketdata.prices.PriceSubscription;
import com.marketdata.prices.SubscriptionRegistry;
import com.marketdata.domain.Topic;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import tools.jackson.databind.json.JsonMapper;

class WSPriceSubscribeHandlerTest {

    private final SubscriptionRegistry registry = mock(SubscriptionRegistry.class);
    private final PriceSource source = mock(PriceSource.class);
    private final PriceSubscription subscription = mock(PriceSubscription.class);
    private final WebSocketSession session = mock(WebSocketSession.class);
    private final WSPriceSubscribeHandler handler =
            new WSPriceSubscribeHandler(registry, source, JsonMapper.builder().build());

    @BeforeEach
    void connect() {
        when(session.getId()).thenReturn("1");
        when(registry.subscribe(any(), anyInt(), any())).thenReturn(subscription);
        handler.afterConnectionEstablished(session);
    }

    @Test
    void subscribesAndUnsubscribes() throws Exception {
        send("""
                {"action":"subscribe","symbols":["AAPL","MSFT"]}""");
        verify(registry).add(new Topic.ForSymbol("AAPL"), subscription);
        verify(registry).add(new Topic.ForSymbol("MSFT"), subscription);
        verify(registry, never()).remove(any(), any());

        send("""
                {"action":"unsubscribe","symbols":["MSFT"]}""");
        verify(registry).remove(new Topic.ForSymbol("MSFT"), subscription);
    }

    @Test
    void subscribesToVendors() throws Exception {
        send("""
                {"action":"subscribe","vendors":["a"]}""");
        verify(registry).add(new Topic.ForVendor("a"), subscription);

        send("""
                {"action":"unsubscribe","vendors":["a"]}""");
        verify(registry).remove(new Topic.ForVendor("a"), subscription);
    }

    @Test
    void subscribesToEachSymbolFromEachVendorWhenBothAreGiven() throws Exception {
        send("""
                {"action":"subscribe","symbols":["aapl","MSFT"],"vendors":["a","b"]}""");

        verify(registry).add(new Topic.ForSourceAndSymbol("a", "AAPL"), subscription);
        verify(registry).add(new Topic.ForSourceAndSymbol("a", "MSFT"), subscription);
        verify(registry).add(new Topic.ForSourceAndSymbol("b", "AAPL"), subscription);
        verify(registry).add(new Topic.ForSourceAndSymbol("b", "MSFT"), subscription);
        verify(registry, times(4)).add(any(), any());
    }

    @Test
    void disconnectingRemovesEverySymbolThenClosesSubscription() throws Exception {
        send("""
                {"action":"subscribe","symbols":["AAPL","MSFT"]}""");

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);

        var inOrder = inOrder(registry, subscription);
        inOrder.verify(registry, times(2)).remove(any(), eq(subscription));
        inOrder.verify(subscription).close();
        verify(registry).remove(new Topic.ForSymbol("AAPL"), subscription);
        verify(registry).remove(new Topic.ForSymbol("MSFT"), subscription);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            not json                                    | message is not a valid subscription request
            null                                        | message is not a valid subscription request
            {"action":"publish","symbols":["AAPL"]}     | message is not a valid subscription request
            {"symbol":"AAPL","bid":1,"ask":3,"last":2}  | action is required
            {"action":"subscribe"}                      | symbols or vendors is required
            {"action":"subscribe","symbols":[]}         | symbols must list at least one symbol, none of them blank
            {"action":"subscribe","symbols":["A"," "]}  | symbols must list at least one symbol, none of them blank
            {"action":"subscribe","symbols":[null]}     | symbols must list at least one symbol, none of them blank
            {"action":"subscribe","vendors":[" "]}      | vendors must list at least one vendor, none of them blank
            {"action":"subscribe","symbols":["A"],"vendors":[]} | vendors must list at least one vendor, none of them blank
            {"action":"subscribe","symbols":[],"vendors":["a"]} | symbols must list at least one symbol, none of them blank
            """)
    void repliesWithErrorForInvalidMessage(String payload, String error) throws Exception {
        send(payload);

        verify(session).sendMessage(new TextMessage("{\"error\":\"" + error + "\"}"));
        verify(registry, never()).add(any(), any());
    }

    private void send(String payload) throws Exception {
        handler.handleMessage(session, new TextMessage(payload));
    }
}

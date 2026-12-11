package com.marketdata.connectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.marketdata.MarketDataService;
import com.marketdata.TestServices;
import com.marketdata.prices.SubscriptionRegistry;
import com.marketdata.domain.MarketData;
import com.marketdata.domain.PriceEvent;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.domain.Topic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import tools.jackson.databind.json.JsonMapper;

/**
 * Prices are delivered in order on another thread, so to show that one is <em>not</em> sent, these
 * tests publish another after it and check that only that one arrives.
 */
@Timeout(20)
class PriceSubscriberTest {

    private static final Instant START = Instant.now();
    /** As a price, makes its timestamp 31 days ago. */
    private static final int EXPIRED_SECONDS = 31 * 24 * 60 * 60;

    private final SubscriptionRegistry registry = new SubscriptionRegistry();
    private final MarketDataService service = TestServices.marketDataService(registry);
    private final WebSocketSession session = mock(WebSocketSession.class);
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final List<String> received = new CopyOnWriteArrayList<>();
    /** Taken during each send, so holding it makes the client slow. */
    private final Semaphore connection = new Semaphore(1);
    private final PriceSubscriber subscriber = new PriceSubscriber(registry, session, service, jsonMapper);

    @BeforeEach
    void recordMessages() throws Exception {
        doAnswer(call -> {
            connection.acquire();
            connection.release();
            var price = jsonMapper.readTree(call.<TextMessage>getArgument(0).getPayload());
            received.add(price.get("symbol").asString() + " " + price.get("last").asInt());
            return null;
        }).when(session).sendMessage(any());
    }

    @AfterEach
    void close() {
        subscriber.close();
    }

    @Test
    void sendsCurrentPricesThenUpdatesForSubscribedSymbolsOnly() {
        publish("AAPL", 1);
        publish("MSFT", 2);
        publish("IBM", 3);

        subscriber.subscribe(symbols("aapl", "MSFT"));
        assertThat(received).containsExactlyInAnyOrder("AAPL 1", "MSFT 2");

        received.clear();
        publish("IBM", 4);
        publish("MSFT", 5);
        awaitReceived("MSFT 5");
    }

    @Test
    void sendsThePublishedPriceEvenIfANewerOneArrivedBeforeDelivery() throws Exception {
        subscriber.subscribe(symbols("AAPL"));
        connection.acquire();
        publish("AAPL", 1);
        verify(session, timeout(5_000)).sendMessage(any()); // now stuck sending AAPL 1

        publish("AAPL", 2);
        publish("AAPL", 3); // in the cache before AAPL 2 is delivered
        connection.release();

        awaitReceived("AAPL 1", "AAPL 2", "AAPL 3");
    }

    @Test
    void sendsFirstPriceForSymbolThatHadNone() {
        subscriber.subscribe(symbols("NEW"));
        assertThat(received).isEmpty();

        publish("NEW", 1);
        awaitReceived("NEW 1");
    }

    @Test
    void slowClientReceivesEveryPublishedPriceInOrder() throws Exception {
        subscriber.subscribe(symbols("AAPL", "MSFT"));
        connection.acquire();
        publish("AAPL", 1);
        verify(session, timeout(5_000)).sendMessage(any()); // now stuck sending AAPL 1

        IntStream.rangeClosed(2, 50).forEach(price -> publish("AAPL", price));
        publish("MSFT", 60);
        connection.release();

        String[] expected = Stream.concat(
                IntStream.rangeClosed(1, 50).mapToObj(price -> "AAPL " + price),
                Stream.of("MSFT 60")).toArray(String[]::new);
        awaitReceived(expected);
    }

    @Test
    void disconnectsClientThatFallsTooFarBehind() throws Exception {
        subscriber.subscribe(symbols("AAPL"));
        connection.acquire();

        IntStream.rangeClosed(1, PriceSubscriber.QUEUE_CAPACITY + 2).forEach(price -> publish("AAPL", price));

        verify(session, timeout(5_000)).close(CloseStatus.SESSION_NOT_RELIABLE);
        connection.release();
    }

    @Test
    void subscribingTwiceDoesNotDuplicatePrices() {
        publish("AAPL", 1);
        subscriber.subscribe(symbols("AAPL", "aapl"));
        subscriber.subscribe(symbols("AAPL"));
        publish("AAPL", 2);

        awaitReceived("AAPL 1", "AAPL 2");
    }

    @Test
    void unsubscribingStopsThatSymbolIncludingQueuedPrices() throws Exception {
        subscriber.subscribe(symbols("AAPL", "MSFT"));
        connection.acquire();
        publish("MSFT", 1);
        verify(session, timeout(5_000)).sendMessage(any()); // now stuck sending MSFT 1
        publish("AAPL", 2);

        subscriber.unsubscribe(symbols("aapl", "NEVER_SUBSCRIBED"));
        publish("AAPL", 3);
        publish("MSFT", 4);
        connection.release();

        awaitReceived("MSFT 1", "MSFT 4");
    }

    @Test
    void resubscribingSendsCurrentPriceAgain() {
        publish("AAPL", 1);
        subscriber.subscribe(symbols("AAPL"));
        subscriber.unsubscribe(symbols("AAPL"));
        subscriber.subscribe(symbols("AAPL"));

        assertThat(received).containsExactly("AAPL 1", "AAPL 1");
    }

    @Test
    void rejectsWholeRequestOverTheSubscriptionLimit() {
        publish("A", 1);
        publish("B", 1);
        subscriber.subscribe(IntStream.range(1, PriceSubscriber.MAX_SUBSCRIPTIONS)
                .mapToObj(i -> new Topic.ForSymbol("S" + i)));

        assertThatThrownBy(() -> subscriber.subscribe(symbols("A", "B")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot have more than 100 subscriptions");
        assertThat(received).isEmpty();

        subscriber.subscribe(symbols("A")); // exactly at the limit
        assertThat(received).containsExactly("A 1");
    }

    @Test
    void closingPreventsNewSubscriptions() {
        publish("AAPL", 1);
        subscriber.close();
        subscriber.subscribe(symbols("AAPL"));

        assertThat(received).isEmpty();
    }

    @Test
    void failedSendClosesSession() throws Exception {
        subscriber.subscribe(symbols("AAPL"));
        doThrow(new IOException("broken pipe")).when(session).sendMessage(any());

        publish("AAPL", 1);

        verify(session, timeout(5_000)).close(CloseStatus.SESSION_NOT_RELIABLE);
    }

    @Test
    void sendsOnlyRequestedSymbolFromRequestedVendor() {
        publish("AAPL", 5, "a");
        publish("AAPL", 1, "b");
        subscriber.subscribe(Stream.of(new Topic.ForSourceAndSymbol("b", "aapl")));

        publish("AAPL", 6, "a");
        publish("MSFT", 7, "b");
        publish("AAPL", 2, "b"); // older than the other vendor's price, but still this vendor's latest

        awaitReceived("AAPL 1", "AAPL 2");
    }

    @Test
    void sendsEverySymbolFromRequestedVendor() {
        publish("AAPL", 1, "a");
        publish("MSFT", 2, "a");
        publish("AAPL", 3, "b");
        subscriber.subscribe(Stream.of(new Topic.ForVendor("a")));
        assertThat(received).containsExactlyInAnyOrder("AAPL 1", "MSFT 2");

        received.clear();
        publish("AAPL", 4, "b");
        publish("IBM", 5, "a"); // not published by the vendor before
        publish("MSFT", 6, "a");
        awaitReceived("IBM 5", "MSFT 6");
    }

    @Test
    void symbolSubscriptionSkipsPricesOlderThanAnotherVendors() {
        subscriber.subscribe(symbols("AAPL"));
        publish("AAPL", 5, "a");
        publish("AAPL", 1, "b");
        publish("AAPL", 6, "b");

        assertThat(lastReceived("AAPL 6")).doesNotContain("AAPL 1");
    }

    @Test
    void sendsPriceOnceWhenItMatchesSeveralSubscriptions() {
        subscriber.subscribe(Stream.of(new Topic.ForSymbol("AAPL"), new Topic.ForVendor("a"),
                new Topic.ForSourceAndSymbol("a", "AAPL")));
        publish("AAPL", 1, "a");
        awaitReceived("AAPL 1");
        publish("MSFT", 2, "a");

        awaitReceived("AAPL 1", "MSFT 2");
    }

    @Test
    void unsubscribingFromVendorLeavesOtherSubscriptions() {
        subscriber.subscribe(Stream.of(new Topic.ForVendor("a"), new Topic.ForSymbol("AAPL")));
        subscriber.unsubscribe(Stream.of(new Topic.ForVendor("a")));

        publish("MSFT", 1, "a");
        publish("AAPL", 2, "a");

        awaitReceived("AAPL 2");
    }

    @Test
    void sendsNothingForExpiredPriceButStaysSubscribed() throws Exception {
        service.put(price("AAPL", -EXPIRED_SECONDS, "vendor")); // as if loaded from a snapshot
        doNothing().when(session).sendMessage(any());
        subscriber.subscribe(symbols("AAPL"));
        verify(session, never()).sendMessage(any());

        recordMessages();
        publish("AAPL", 1);
        awaitReceived("AAPL 1");
    }

    @Test
    void ignoresPriceThatExpiredBeforeDelivery() {
        subscriber.subscribe(Stream.of(new Topic.ForSymbol("AAPL"), new Topic.ForVendor("vendor")));
        // Publishing rejects expired prices, so this stands for one that expired while queued
        registry.dispatch(new PriceEvent(price("AAPL", -EXPIRED_SECONDS, "vendor"), true));
        publish("MSFT", 1);

        awaitReceived("MSFT 1");
    }

    private static Stream<Topic> symbols(String... symbols) {
        return Stream.of(symbols).map(Topic.ForSymbol::new);
    }

    private List<String> lastReceived(String price) {
        await().untilAsserted(() -> assertThat(received).endsWith(price));
        return received;
    }

    private void publish(String symbol, int price) {
        publish(symbol, price, "vendor");
    }

    private void publish(String symbol, int price, String vendor) {
        service.publish(price(symbol, price, vendor));
    }

    private static PublishedMarketData price(String symbol, int price, String vendor) {
        BigDecimal p = BigDecimal.valueOf(price);
        var data = new MarketData(symbol, p, p, p, START.plusSeconds(price));
        return new PublishedMarketData(data, vendor, START);
    }

    private void awaitReceived(String... prices) {
        await().untilAsserted(() -> assertThat(received).containsExactly(prices));
    }
}

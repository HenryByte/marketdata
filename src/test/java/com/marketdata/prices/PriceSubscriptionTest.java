package com.marketdata.prices;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import com.marketdata.MarketDataService;
import com.marketdata.TestServices;
import com.marketdata.domain.MarketData;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.domain.PriceEvent;
import com.marketdata.domain.Topic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class PriceSubscriptionTest {

    private static final Instant START = Instant.parse("2026-12-09T10:00:00Z");

    private final SubscriptionRegistry registry = new SubscriptionRegistry();
    private final MarketDataService service = TestServices.marketDataService(registry);
    private final List<String> received = new CopyOnWriteArrayList<>();
    private final AtomicInteger overflows = new AtomicInteger();
    /** Holds up listeners that wait for it. */
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void releaseListeners() {
        release.countDown();
    }

    @Test
    void deliversEveryPriceInOrderOnAnotherThread() {
        var thread = new AtomicReference<Thread>();
        subscribe(event -> {
            thread.set(Thread.currentThread());
            record(event);
        }, 1_000, Topic.ALL_PRICES);

        IntStream.rangeClosed(1, 500).forEach(price -> publish("AAPL", price));

        awaitReceived(IntStream.rangeClosed(1, 500).mapToObj(price -> "AAPL " + price).toArray(String[]::new));
        assertThat(thread.get()).isNotEqualTo(Thread.currentThread());
    }

    @Test
    void blockedListenerDoesNotHoldUpPublisherOrOtherListeners() {
        subscribe(event -> awaitRelease(), 10, Topic.ALL_PRICES);
        subscribe(this::record, 10, Topic.ALL_PRICES);

        publish("AAPL", 1);
        publish("AAPL", 2);

        awaitReceived("AAPL 1", "AAPL 2");
    }

    @Test
    void deliversOnlySubscribedTopics() {
        PriceSubscription subscription =
                subscribe(this::record, 10, new Topic.ForSymbol("aapl"), new Topic.ForSymbol("MSFT"));

        publish("AAPL", 1);
        publish("IBM", 2);
        registry.remove(new Topic.ForSymbol("AAPL"), subscription);
        publish("AAPL", 3);
        publish("MSFT", 4);

        awaitReceived("AAPL 1", "MSFT 4");
    }

    @Test
    void deliversPriceOnceWhenItMatchesSeveralTopics() {
        subscribe(this::record, 10, Topic.ALL_PRICES, new Topic.ForSymbol("AAPL"));

        publish("AAPL", 1);
        publish("AAPL", 2);

        awaitReceived("AAPL 1", "AAPL 2");
    }

    @Test
    void marksPricesIgnoredByTheCacheAsNotCurrent() {
        List<Boolean> current = new CopyOnWriteArrayList<>();
        subscribe(event -> current.add(event.current()), 10, Topic.ALL_PRICES);

        publish("AAPL", 2);
        publish("AAPL", 1); // has an earlier timestamp

        await().untilAsserted(() -> assertThat(current).containsExactly(true, false));
    }

    @Test
    void continuesAfterListenerFails() {
        subscribe(event -> {
            record(event);
            throw new IllegalStateException("expected by test");
        }, 10, Topic.ALL_PRICES);

        publish("AAPL", 1);
        publish("AAPL", 2);

        awaitReceived("AAPL 1", "AAPL 2");
    }

    @Test
    void dropsPricesAndReportsItOnceWhenQueueIsFull() {
        var started = new CountDownLatch(1);
        PriceSubscription subscription = subscribe(event -> {
            started.countDown();
            awaitRelease();
            record(event);
        }, 2, Topic.ALL_PRICES);

        publish("AAPL", 1);
        awaitLatch(started); // so that 1 is being handled, and the queue is empty
        IntStream.rangeClosed(2, 6).forEach(price -> publish("AAPL", price));
        release.countDown();

        awaitReceived("AAPL 1", "AAPL 2", "AAPL 3");
        await().untilAsserted(() -> assertThat(overflows).hasValue(1));
        assertThat(subscription.dropped()).isEqualTo(3);
    }

    @Test
    void closingDeliversQueuedPricesButNoNewOnesThenEndsTheThread() throws Exception {
        var thread = new AtomicReference<Thread>();
        var started = new CountDownLatch(1);
        PriceSubscription subscription = subscribe(event -> {
            thread.set(Thread.currentThread());
            started.countDown();
            awaitRelease();
            record(event);
        }, 10, Topic.ALL_PRICES);
        publish("AAPL", 1);
        publish("AAPL", 2);
        awaitLatch(started);

        subscription.close();
        publish("AAPL", 3);
        release.countDown();

        thread.get().join();
        assertThat(received).containsExactly("AAPL 1", "AAPL 2");
    }

    @Test
    void closingEndsAnIdleThread() throws Exception {
        var thread = new AtomicReference<Thread>();
        PriceSubscription subscription =
                subscribe(event -> thread.set(Thread.currentThread()), 10, Topic.ALL_PRICES);
        publish("AAPL", 1);
        await().until(() -> thread.get() != null && thread.get().getState() == Thread.State.WAITING);

        subscription.close();

        thread.get().join();
    }

    private PriceSubscription subscribe(PriceListener listener, int capacity, Topic... topics) {
        PriceSubscription subscription = registry.subscribe(listener, capacity, overflows::incrementAndGet);
        for (Topic topic : topics) {
            registry.add(topic, subscription);
        }
        return subscription;
    }

    private void publish(String symbol, int price) {
        BigDecimal p = BigDecimal.valueOf(price);
        var data = new MarketData(symbol, p, p, p, START.plusSeconds(price));
        service.publish(new PublishedMarketData(data, "vendor", START));
    }

    private void record(PriceEvent event) {
        received.add(event.price().marketData().symbol() + " " + event.price().marketData().last());
    }

    private void awaitReceived(String... prices) {
        await().untilAsserted(() -> assertThat(received).containsExactly(prices));
    }

    private void awaitRelease() {
        awaitLatch(release);
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}

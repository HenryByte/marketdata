package com.marketdata.connectors;

import com.marketdata.connectors.models.PriceMessage;
import com.marketdata.domain.PriceEvent;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.domain.Topic;
import com.marketdata.prices.PriceSource;
import com.marketdata.prices.PriceSubscription;
import com.marketdata.prices.SubscriptionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One connected client and the topics it is subscribed to.
 *
 * <p>Each published price is sent as it was published, in the order received, skipping any older than
 * one already sent for the same topic and symbol. A slow client is disconnected if it falls too far behind.
 */
class PriceSubscriber {

    static final int MAX_SUBSCRIPTIONS = 100;
    static final int QUEUE_CAPACITY = 1_000;

    private static final Logger log = LoggerFactory.getLogger(PriceSubscriber.class);

    private final WebSocketSession session;
    private final PriceSource source;
    private final JsonMapper jsonMapper;
    private final PriceSubscription subscription;
    private final SubscriptionRegistry registry;

    /**
     * The last price sent for each subscribed topic, by symbol. The inner maps are guarded by
     * {@link #sendLock}.
     */
    private final Map<Topic, Map<String, PublishedMarketData>> lastSent = new ConcurrentHashMap<>();
    private boolean closed; // guarded by this

    /**
     * Sessions don't support concurrent sends. A failed send closes this subscriber, so to avoid
     * deadlock this must never be acquired while holding the lock on {@code this}.
     */
    private final Lock sendLock = new ReentrantLock();

    PriceSubscriber(SubscriptionRegistry registry, WebSocketSession session, PriceSource source, JsonMapper jsonMapper) {
        this.registry = registry;
        this.session = session;
        this.source = source;
        this.jsonMapper = jsonMapper;
        this.subscription = registry.subscribe(this::onPrice, QUEUE_CAPACITY, () -> disconnect("too slow"));
    }

    /**
     * Starts sending prices for the topics, beginning with any current ones. Topics already subscribed
     * to are unaffected.
     *
     * @throws IllegalArgumentException if this would exceed {@link #MAX_SUBSCRIPTIONS}, in which case
     *                                  none are added
     */
    void subscribe(Stream<Topic> topics) {
        // Listen before sending the current prices, so that no change is missed in between.
        listenTo(topics).forEach(this::sendCurrent);
    }

    /**
     * Returns the topics that were not already subscribed to.
     */
    private synchronized Set<Topic> listenTo(Stream<Topic> topics) {
        if (closed) {
            return Set.of();
        }
        Set<Topic> added = topics
                .filter(topic -> !lastSent.containsKey(topic))
                .distinct()
                .limit(MAX_SUBSCRIPTIONS + 1) // enough to know there are too many
                .collect(Collectors.toSet());
        if (lastSent.size() + added.size() > MAX_SUBSCRIPTIONS) {
            throw new IllegalArgumentException("cannot have more than " + MAX_SUBSCRIPTIONS + " subscriptions");
        }
        for (Topic topic : added) {
            lastSent.put(topic, new HashMap<>());
            registry.add(topic, subscription);
        }
        return added;
    }

    synchronized void unsubscribe(Stream<Topic> topics) {
        topics.filter(lastSent::containsKey).forEach(topic -> {
            registry.remove(topic, subscription);
            lastSent.remove(topic);
        });
    }

    /**
     * Ends all subscriptions, and ignores any further ones.
     */
    synchronized void close() {
        closed = true;
        for (Topic topic : lastSent.keySet()) {
            registry.remove(topic, subscription);
        }
        subscription.close();
        lastSent.clear();
    }

    void sendError(String message) {
        sendLock.lock();
        try {
            send(Map.of("error", message));
        } finally {
            sendLock.unlock();
        }
    }

    /**
     * Sends the event's price once if it belongs to any subscribed topic it is new for. A symbol topic
     * skips it if a newer price from another vendor was already in the cache when it was published.
     */
    private void onPrice(PriceEvent event) {
        PublishedMarketData price = event.price();
        if (source.isExpired(price)) {
            return; // expired while waiting in the queue, so treated as never having existed
        }
        sendLock.lock();
        try {
            boolean send = false;
            for (Topic topic : Topic.of(price)) {
                if (lastSent.containsKey(topic) && (event.current() || !(topic instanceof Topic.ForSymbol))) {
                    send |= markSent(topic, price);
                }
            }
            if (send) {
                send(PriceMessage.of(price));
            }
        } finally {
            sendLock.unlock();
        }
    }

    /**
     * Sends the current prices for a new subscription. Any that have expired are left out, as if there
     * were none yet.
     */
    private void sendCurrent(Topic topic) {
        sendLock.lock();
        try {
            for (PublishedMarketData price : current(topic)) {
                if (markSent(topic, price)) {
                    send(PriceMessage.of(price));
                }
            }
        } finally {
            sendLock.unlock();
        }
    }

    private Collection<PublishedMarketData> current(Topic topic) {
        return switch (topic) {
            case Topic.ForSymbol(String symbol) -> source.get(symbol).stream().toList();
            case Topic.ForSourceAndSymbol(String vendor, String symbol) ->
                    source.get(symbol, vendor).stream().toList();
            case Topic.ForVendor(String vendor) -> source.getAllForVendor(vendor);
            case Topic.AllPrices() -> List.of(); // clients have no way to request this
        };
    }

    /**
     * Records a price as sent for a topic, unless it is older than the one last sent for its symbol.
     * Must be called with {@link #sendLock} held.
     *
     * @return whether to send it, i.e. false if it already was, it is older than one already sent, or the
     * client has since unsubscribed
     */
    private boolean markSent(Topic topic, PublishedMarketData price) {
        Map<String, PublishedMarketData> last = lastSent.get(topic);
        if (last == null) {
            return false;
        }
        String symbol = price.marketData().symbol();
        PublishedMarketData previous = last.get(symbol);
        if (previous == price
                || previous != null && price.marketData().timestamp().isBefore(previous.marketData().timestamp())) {
            return false;
        }
        last.put(symbol, price);
        return true;
    }

    /**
     * Must be called with {@link #sendLock} held.
     */
    private void send(Object message) {
        try {
            session.sendMessage(new TextMessage(jsonMapper.writeValueAsString(message)));
        } catch (IOException | IllegalStateException e) { // the latter if the session is already closing
            disconnect(e.toString());
        }
    }

    private void disconnect(String reason) {
        log.info("Dropping price subscriber {}: {}", session.getId(), reason);
        close();
        try {
            session.close(CloseStatus.SESSION_NOT_RELIABLE);
        } catch (IOException | IllegalStateException ignored) {
            // Already broken, so there is nothing more to do
        }
    }
}

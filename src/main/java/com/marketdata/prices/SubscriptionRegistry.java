package com.marketdata.prices;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.marketdata.domain.PriceEvent;
import com.marketdata.domain.Topic;
import org.springframework.stereotype.Component;


/**
 * Which subscriptions receive each topic. Whoever adds a subscription must also remove it, from every
 * topic, before closing it.
 */
@Component
public class SubscriptionRegistry {

    /** Sets are only changed inside compute, so one being removed as empty can't gain a subscription. */
    private final Map<Topic, Set<PriceSubscription>> subscriptions = new ConcurrentHashMap<>();

    /**
     * Creates and starts a subscription, which receives prices once it is {@link #add added} to topics.
     * It has its own queue and thread, so a slow listener doesn't hold up publishers or other listeners.
     *
     * <p>If two publishers send the same symbol at the same moment, their events may not be in the
     * order the cache was updated. Use {@link PriceSource#get} if only the latest price matters.
     *
     * @param capacity   how many prices can be waiting for the listener; any more are dropped
     * @param onOverflow called on a separate thread when prices start being dropped, and not again
     *                   until the listener has caught up
     */
    public PriceSubscription subscribe(PriceListener listener, int capacity, Runnable onOverflow) {
        var subscription = new PriceSubscription(listener, capacity, onOverflow);
        subscription.start();
        return subscription;
    }

    /** Starts sending a topic to a subscription. A price in several of its topics is only sent once. */
    public void add(Topic topic, PriceSubscription subscription) {
        subscriptions.compute(topic, (key, existing) -> {
            Set<PriceSubscription> set = existing == null ? ConcurrentHashMap.newKeySet() : existing;
            set.add(subscription);
            return set;
        });
    }

    /** Stops sending a topic to a subscription. Prices already queued are still delivered. */
    public void remove(Topic topic, PriceSubscription subscription) {
        subscriptions.computeIfPresent(topic, (key, set) -> {
            set.remove(subscription);
            return set.isEmpty() ? null : set;
        });
    }

    /** Queues the event for every subscription to any of its topics, once each. Never blocks. */
    public void dispatch(PriceEvent event) {
        Topic.of(event.price()).stream()
                .flatMap(topic -> subscriptions.getOrDefault(topic, Set.of()).stream())
                .distinct()
                .forEach(subscription -> subscription.offer(event));
    }
}

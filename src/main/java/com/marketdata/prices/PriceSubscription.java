package com.marketdata.prices;

import com.marketdata.domain.PriceEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A listener, and the queue and thread that deliver prices to it. Which prices it receives is decided
 * by the {@link SubscriptionRegistry}. Must be closed when no longer needed, to end the thread.
 */
public class PriceSubscription implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(PriceSubscription.class);

    /**
     * Wakes the thread if it is waiting for a price when the subscription is closed.
     */
    private static final PriceEvent WAKE_UP = new PriceEvent(null, false);

    private final PriceListener listener;
    private final Runnable onOverflow;
    private final BlockingQueue<PriceEvent> queue;
    private final AtomicBoolean overflowing = new AtomicBoolean();
    private final AtomicLong dropped = new AtomicLong();
    private volatile boolean closed;

    PriceSubscription(PriceListener listener, int capacity, Runnable onOverflow) {
        this.listener = listener;
        this.onOverflow = onOverflow;
        this.queue = new LinkedBlockingQueue<>(capacity);
    }

    void start() {
        Thread.ofVirtual().name("price-listener").start(this::deliver);
    }

    /**
     * Stops accepting prices, and ends the thread once those already queued have been delivered. Returns
     * immediately. Does not remove this from the {@link SubscriptionRegistry}, so do that first.
     */
    @Override
    public void close() {
        closed = true;
        queue.offer(WAKE_UP); // if the queue is full, the thread isn't waiting
    }

    /**
     * Queues a price for the listener. Called by publishers, so never blocks.
     */
    void offer(PriceEvent event) {
        if (closed || queue.offer(event)) {
            return;
        }
        dropped.incrementAndGet();
        if (overflowing.compareAndSet(false, true)) {
            log.warn("Price listener is too slow, so prices are being dropped");
            Thread.startVirtualThread(onOverflow);
        }
    }

    /** How many prices have been dropped because the queue was full, since this was created. */
    public long dropped() {
        return dropped.get();
    }

    private void deliver() {
        try {
            while (!closed || !queue.isEmpty()) {
                PriceEvent event = queue.take();
                if (event == WAKE_UP) {
                    continue;
                }
                try {
                    listener.onPrice(event);
                } catch (RuntimeException e) {
                    log.error("Price listener failed for {}", event, e);
                }
                if (queue.isEmpty()) {
                    overflowing.set(false);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

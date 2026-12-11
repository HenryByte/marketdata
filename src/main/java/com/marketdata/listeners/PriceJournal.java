package com.marketdata.listeners;

import com.marketdata.config.PriceStoreConfig;
import com.marketdata.domain.PriceEvent;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.domain.Topic;
import com.marketdata.prices.PriceSubscription;
import com.marketdata.prices.SubscriptionRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static java.nio.file.StandardOpenOption.APPEND;
import static java.nio.file.StandardOpenOption.CREATE;

/**
 * An optional audit log of every price published, appended to a {@code <symbol>.jsonl} file per symbol,
 * including prices the cache ignored for being older than the one it had. Unlike the
 * {@link PriceSnapshotStore}, it is never read back; it shows what else could listen to prices.
 *
 * <p>Only created if {@code marketdata.priceJournalDir} is set. If it can't keep up, prices are left out
 * of the journal and an error is logged, rather than slowing down or stopping the cache.
 */
@Service
@ConditionalOnProperty(prefix = "marketdata", name = "price-journal-dir")
@EnableConfigurationProperties(PriceStoreConfig.class)
class PriceJournal {

    static final int QUEUE_CAPACITY = 1_000;

    private static final Logger log = LoggerFactory.getLogger(PriceJournal.class);

    private final Path journalDir;
    private final SubscriptionRegistry registry;
    private final JsonMapper jsonMapper;
    private final PriceSubscription subscription;
    /** Guarded by this, as prices are written on the subscription's thread but closed on another. */
    private final Map<String, BufferedWriter> writers = new HashMap<>();
    private boolean closed; // guarded by this

    PriceJournal(SubscriptionRegistry registry, JsonMapper jsonMapper, PriceStoreConfig properties) throws IOException {
        this.registry = registry;
        this.journalDir = Files.createDirectories(properties.priceJournalDir());
        this.jsonMapper = jsonMapper;
        this.subscription = registry.subscribe(this::onPrice, QUEUE_CAPACITY,
                () -> log.error("Price journal is too slow, so prices are being left out of it"));
        this.registry.add(Topic.ALL_PRICES, subscription);
        log.info("Journalling every published price to {}", journalDir);
    }

    /**
     * Appends the price to its symbol's journal. If that fails, the file is closed so the next price
     * reopens it, and the error is thrown so that it is logged.
     */
    synchronized void onPrice(PriceEvent event) {
        if (closed) {
            return;
        }
        PublishedMarketData price = event.price();
        String symbol = price.marketData().symbol();
        try {
            BufferedWriter writer = writerFor(symbol);
            writer.write(jsonMapper.writeValueAsString(price));
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            closeQuietly(writers.remove(symbol));
            throw new UncheckedIOException("Could not journal " + price, e);
        }
    }

    private BufferedWriter writerFor(String symbol) throws IOException {
        BufferedWriter writer = writers.get(symbol);
        if (writer == null) {
            String name = URLEncoder.encode(symbol, StandardCharsets.UTF_8) + ".jsonl";
            writer = Files.newBufferedWriter(journalDir.resolve(name), StandardCharsets.UTF_8, CREATE, APPEND);
            writers.put(symbol, writer);
        }
        return writer;
    }

    @PreDestroy
    void close() {
        registry.remove(Topic.ALL_PRICES, subscription);
        subscription.close();
        synchronized (this) {
            closed = true;
            writers.values().forEach(PriceJournal::closeQuietly);
            writers.clear();
        }
        if (subscription.dropped() > 0) {
            log.error("Price journal left out {} prices, as it could not keep up", subscription.dropped());
        }
    }

    private static void closeQuietly(BufferedWriter writer) {
        if (writer == null) {
            return;
        }
        try {
            writer.close();
        } catch (IOException e) {
            log.warn("Could not close a price journal file", e);
        }
    }
}

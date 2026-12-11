package com.marketdata.listeners;

import com.marketdata.MarketDataService;
import com.marketdata.config.PriceStoreConfig;
import com.marketdata.domain.PriceEvent;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.domain.Topic;
import com.marketdata.prices.PriceSubscription;
import com.marketdata.prices.SubscriptionRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * Keeps prices across restarts. Whenever a price is published, the latest price from each vendor for
 * its symbol is written to a {@code <symbol>.jsonl} snapshot, replacing the old one atomically. At
 * startup, the snapshots are loaded back into the cache. Saving is mandatory, so
 * {@code marketdata.priceSnapshotDir} must be set.
 */
@Service
@EnableConfigurationProperties(PriceStoreConfig.class)
class PriceSnapshotStore implements ApplicationRunner {

    static final int QUEUE_CAPACITY = 1_000;

    private static final Logger log = LoggerFactory.getLogger(PriceSnapshotStore.class);
    private static final String EXTENSION = ".jsonl";

    private final Path dir;
    private final MarketDataService service;
    private final SubscriptionRegistry registry;
    private final JsonMapper jsonMapper;
    private final PriceSubscription subscription;

    PriceSnapshotStore(
            MarketDataService service,
            SubscriptionRegistry registry,
            JsonMapper jsonMapper,
            PriceStoreConfig properties
    ) throws IOException {
        this.service = service;
        this.registry = registry;
        if (properties.priceSnapshotDir() == null) {
            // Without snapshots, every price would be lost on restart
            throw new IllegalStateException("marketdata.priceSnapshotDir must be set, as saving prices is mandatory");
        }
        this.dir = Files.createDirectories(properties.priceSnapshotDir());
        this.jsonMapper = jsonMapper;
        this.subscription = registry.subscribe(this::onPrice, QUEUE_CAPACITY, () -> {
            throw new RuntimeException("Throughput issue with price saver, program exiting.");
        });
        this.registry.add(Topic.ALL_PRICES, subscription);
    }

    @Override
    public void run(ApplicationArguments args) {
        load();
    }

    /**
     * Puts every price from the snapshots into the cache. Uses {@link MarketDataService#put}, so
     * subscribers (including this store) aren't told. A file that can't be read is skipped, so that one
     * bad file doesn't stop startup.
     */
    void load() {
        List<Path> files;
        try (Stream<Path> entries = Files.list(dir)) {
            files = entries.filter(file -> file.getFileName().toString().endsWith(EXTENSION)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list saved prices in " + dir, e);
        }
        int loaded = 0;
        for (Path file : files) {
            try {
                List<PublishedMarketData> prices = readFile(file);
                prices.forEach(service::put);
                loaded += prices.size();
            } catch (IOException | UncheckedIOException | JacksonException | IllegalArgumentException e) {
                log.warn("Skipping saved prices in {}, as it could not be read", file, e);
            }
        }
        log.info("Loaded {} saved prices from {} files in {}", loaded, files.size(), dir);
    }

    void onPrice(PriceEvent event) {
        String symbol = event.price().marketData().symbol();
        try {
            writeFile(fileFor(symbol), service.getAllForSymbol(symbol));
        } catch (IOException ioException) {
            throw new RuntimeException("Unable to save price backup, exiting", ioException);
        }
    }

    private Path fileFor(String symbol) {
        return dir.resolve(URLEncoder.encode(symbol, StandardCharsets.UTF_8) + EXTENSION);
    }

    /** Reads the whole file before any of it is used, so a bad line leaves none of it in the cache. */
    private List<PublishedMarketData> readFile(Path file) throws IOException {
        try (Stream<String> lines = Files.lines(file)) {
            return lines.filter(line -> !line.isBlank())
                    .map(line -> jsonMapper.readValue(line, PublishedMarketData.class))
                    .toList();
        }
    }

    /** Replaces the file with one JSON line per item. If anything fails, the old file is left as it was. */
    private void writeFile(Path file, Collection<PublishedMarketData> items) throws IOException {
        // Same directory, so the rename stays on one filesystem and can be atomic
        Path temp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, WRITE);
                 BufferedWriter writer = new BufferedWriter(Channels.newWriter(channel, StandardCharsets.UTF_8))) {
                for (PublishedMarketData item : items) {
                    writer.write(jsonMapper.writeValueAsString(item));
                    writer.newLine();
                }
                writer.flush();
                channel.force(true); // make sure the bytes are on disk before the rename makes them visible
            }
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp); // only left behind if something failed before the move
        }
    }

    @PreDestroy
    void close() {
        registry.remove(Topic.ALL_PRICES, subscription);
        subscription.close();
    }
}

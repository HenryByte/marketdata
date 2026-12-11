package com.marketdata.listeners;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Stream;

import com.marketdata.MarketDataService;
import com.marketdata.TestServices;
import com.marketdata.config.PriceStoreConfig;
import com.marketdata.domain.MarketData;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.prices.SubscriptionRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class PriceSnapshotStoreTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final SubscriptionRegistry registry = new SubscriptionRegistry();
    private final MarketDataService service = TestServices.marketDataService(registry);
    private PriceSnapshotStore store;

    @AfterEach
    void close() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    void loadsSavedPricesOverOlderOnes(@TempDir Path dir) throws Exception {
        PublishedMarketData older = price("IBM", "dummy", Instant.now().minus(2, ChronoUnit.DAYS));
        service.put(older);
        PublishedMarketData saved = price("IBM", "bloomberg", Instant.now().minus(1, ChronoUnit.HOURS));
        Files.writeString(dir.resolve("IBM.jsonl"), jsonMapper.writeValueAsString(saved) + "\n");

        store(dir).load();

        assertThat(service.get("IBM")).contains(saved);
        assertThat(service.getAllForSymbol("IBM")).containsExactlyInAnyOrder(older, saved);
    }

    @Test
    void skipsASavedFileThatCannotBeRead(@TempDir Path dir) throws Exception {
        PublishedMarketData good = price("IBM", "bloomberg", Instant.now().minus(1, ChronoUnit.HOURS));
        Files.writeString(dir.resolve("IBM.jsonl"), jsonMapper.writeValueAsString(good) + "\n");
        Files.writeString(dir.resolve("TSLA.jsonl"), jsonMapper.writeValueAsString(
                price("TSLA", "bloomberg", Instant.now().minus(1, ChronoUnit.HOURS))) + "\nnot json\n");

        store(dir).load();

        assertThat(service.getAll()).containsExactly(good);
    }

    @Test
    void createsTheDirectoryIfMissingAndLoadsNothing(@TempDir Path dir) throws Exception {
        Path missing = dir.resolve("missing");

        store(missing).load();

        assertThat(missing).isDirectory();
        assertThat(service.getAll()).isEmpty();
    }

    @Test
    void savesAPublishedPrice(@TempDir Path dir) throws Exception {
        store(dir);
        PublishedMarketData price = price("IBM", "bloomberg", Instant.now().minus(1, ChronoUnit.HOURS));

        service.publish(price);

        await().untilAsserted(() -> assertThat(saved(dir.resolve("IBM.jsonl"))).containsExactly(price));
    }

    @Test
    void savesTheLatestPriceFromEachVendorForTheSymbol(@TempDir Path dir) throws Exception {
        store(dir);
        PublishedMarketData bloomberg = price("IBM", "bloomberg", Instant.now().minus(2, ChronoUnit.HOURS));
        PublishedMarketData reuters = price("IBM", "reuters", Instant.now().minus(1, ChronoUnit.HOURS));

        service.publish(bloomberg);
        service.publish(reuters);

        await().untilAsserted(() -> assertThat(saved(dir.resolve("IBM.jsonl")))
                .containsExactlyInAnyOrder(bloomberg, reuters));
    }

    @Test
    void replacesTheOldSnapshotWithANewerPrice(@TempDir Path dir) throws Exception {
        store(dir);
        service.publish(price("IBM", "bloomberg", Instant.now().minus(2, ChronoUnit.HOURS)));
        PublishedMarketData newer = price("IBM", "bloomberg", Instant.now().minus(1, ChronoUnit.HOURS));

        service.publish(newer);

        await().untilAsserted(() -> assertThat(saved(dir.resolve("IBM.jsonl"))).containsExactly(newer));
    }

    @Test
    void keepsEachSymbolInItsOwnFileWithoutLeavingTempFiles(@TempDir Path dir) throws Exception {
        store(dir);
        PublishedMarketData ibm = price("IBM", "bloomberg", Instant.now().minus(1, ChronoUnit.HOURS));
        PublishedMarketData slashed = price("BRK/B", "bloomberg", Instant.now().minus(1, ChronoUnit.HOURS));

        service.publish(ibm);
        service.publish(slashed);

        await().untilAsserted(() -> {
            assertThat(saved(dir.resolve("IBM.jsonl"))).containsExactly(ibm);
            assertThat(saved(dir.resolve("BRK%2FB.jsonl"))).containsExactly(slashed);
        });
        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files.map(file -> file.getFileName().toString()))
                    .containsExactlyInAnyOrder("IBM.jsonl", "BRK%2FB.jsonl");
        }
    }

    @Test
    void savedPricesAreLoadedAfterARestart(@TempDir Path dir) throws Exception {
        store(dir);
        PublishedMarketData price = price("IBM", "bloomberg", Instant.now().minus(1, ChronoUnit.HOURS));
        service.publish(price);
        await().untilAsserted(() -> assertThat(saved(dir.resolve("IBM.jsonl"))).containsExactly(price));

        var restartedRegistry = new SubscriptionRegistry();
        var restarted = TestServices.marketDataService(restartedRegistry);
        var restartedStore = new PriceSnapshotStore(restarted, restartedRegistry, jsonMapper,
                new PriceStoreConfig(dir, null));
        try {
            restartedStore.load();
        } finally {
            restartedStore.close();
        }

        assertThat(restarted.get("IBM")).contains(price);
    }

    @Test
    void failsWithoutASnapshotDirectory() {
        assertThatThrownBy(() -> new PriceSnapshotStore(service, registry, jsonMapper, new PriceStoreConfig(null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("marketdata.priceSnapshotDir");
    }

    private List<PublishedMarketData> saved(Path file) throws Exception {
        if (!Files.exists(file)) {
            return List.of();
        }
        return Files.readAllLines(file).stream()
                .map(line -> jsonMapper.readValue(line, PublishedMarketData.class))
                .toList();
    }

    private PriceSnapshotStore store(Path dir) throws Exception {
        store = new PriceSnapshotStore(service, registry, jsonMapper, new PriceStoreConfig(dir, null));
        return store;
    }

    private static PublishedMarketData price(String symbol, String vendor, Instant timestamp) {
        Instant millis = timestamp.truncatedTo(ChronoUnit.MILLIS);
        var data = new MarketData(symbol, new BigDecimal("99.98"), new BigDecimal("100.02"), new BigDecimal("100.00"),
                millis);
        return new PublishedMarketData(data, vendor, millis.plusSeconds(1));
    }
}

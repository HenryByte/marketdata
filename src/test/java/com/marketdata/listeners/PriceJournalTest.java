package com.marketdata.listeners;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class PriceJournalTest {

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final SubscriptionRegistry registry = new SubscriptionRegistry();
    private final MarketDataService service = TestServices.marketDataService(registry);
    private PriceJournal journal;

    @AfterEach
    void close() {
        if (journal != null) {
            journal.close();
        }
    }

    @Test
    void appendsEveryPublishedPriceIncludingOnesOlderThanTheCached(@TempDir Path dir) throws Exception {
        journal(dir);
        PublishedMarketData newer = price("IBM", "bloomberg", NOW);
        PublishedMarketData late = price("IBM", "bloomberg", NOW.minusSeconds(1));
        PublishedMarketData otherVendor = price("IBM", "internal", NOW.minusSeconds(2));

        service.publish(newer);
        service.publish(late);
        service.publish(otherVendor);

        await().untilAsserted(() -> assertThat(journalled(dir.resolve("IBM.jsonl")))
                .containsExactly(newer, late, otherVendor));
    }

    @Test
    void keepsEachSymbolInItsOwnSafelyNamedFile(@TempDir Path dir) throws Exception {
        journal(dir);
        PublishedMarketData ibm = price("IBM", "bloomberg", NOW);
        PublishedMarketData slashed = price("BRK/B", "bloomberg", NOW);

        service.publish(ibm);
        service.publish(slashed);

        await().untilAsserted(() -> {
            assertThat(journalled(dir.resolve("IBM.jsonl"))).containsExactly(ibm);
            assertThat(journalled(dir.resolve("BRK%2FB.jsonl"))).containsExactly(slashed);
        });
        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files.map(file -> file.getFileName().toString()))
                    .containsExactlyInAnyOrder("IBM.jsonl", "BRK%2FB.jsonl");
        }
    }

    @Test
    void appendsToAnExistingJournalAfterARestart(@TempDir Path dir) throws Exception {
        PublishedMarketData before = price("IBM", "bloomberg", NOW.minusSeconds(1));
        Files.writeString(dir.resolve("IBM.jsonl"), jsonMapper.writeValueAsString(before) + "\n");
        journal(dir);
        PublishedMarketData after = price("IBM", "bloomberg", NOW);

        service.publish(after);

        await().untilAsserted(() -> assertThat(journalled(dir.resolve("IBM.jsonl"))).containsExactly(before, after));
    }

    @Test
    void stopsJournallingOnceClosed(@TempDir Path dir) throws Exception {
        journal(dir);
        PublishedMarketData first = price("IBM", "bloomberg", NOW.minusSeconds(1));
        service.publish(first);
        await().untilAsserted(() -> assertThat(journalled(dir.resolve("IBM.jsonl"))).containsExactly(first));

        journal.close();
        journal = null;
        service.publish(price("IBM", "bloomberg", NOW));

        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2))
                .untilAsserted(() -> assertThat(journalled(dir.resolve("IBM.jsonl"))).containsExactly(first));
    }

    @Test
    void isOnlyCreatedWhenTheDirectoryIsSet(@TempDir Path dir) {
        var runner = new ApplicationContextRunner()
                .withBean(SubscriptionRegistry.class)
                .withBean(JsonMapper.class, () -> jsonMapper)
                .withUserConfiguration(PriceJournal.class);

        runner.run(context -> assertThat(context).doesNotHaveBean(PriceJournal.class));
        // Set the same way as in application.yaml
        runner.withPropertyValues("marketdata.priceJournalDir=" + dir)
                .run(context -> assertThat(context).hasSingleBean(PriceJournal.class));
    }

    private List<PublishedMarketData> journalled(Path file) throws Exception {
        if (!Files.exists(file)) {
            return List.of();
        }
        return Files.readAllLines(file).stream()
                .map(line -> jsonMapper.readValue(line, PublishedMarketData.class))
                .toList();
    }

    private void journal(Path dir) throws Exception {
        journal = new PriceJournal(registry, jsonMapper, new PriceStoreConfig(null, dir));
    }

    private static PublishedMarketData price(String symbol, String vendor, Instant timestamp) {
        var data = new MarketData(symbol, new BigDecimal("99.98"), new BigDecimal("100.02"), new BigDecimal("100.00"),
                timestamp);
        return new PublishedMarketData(data, vendor, timestamp.plusSeconds(1));
    }
}

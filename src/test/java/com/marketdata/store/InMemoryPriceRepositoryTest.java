package com.marketdata.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;

import com.marketdata.domain.MarketData;
import com.marketdata.domain.PublishedMarketData;
import org.junit.jupiter.api.Test;

class InMemoryPriceRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");

    private final PriceRepository repository = new InMemoryPriceRepository();

    @Test
    void findsASavedPrice() {
        PublishedMarketData price = price("AAPL", "a", NOW);

        assertThat(repository.saveIfNewer(price)).isEqualTo(price);

        assertThat(repository.find("AAPL", "a")).contains(price);
    }

    @Test
    void findsNothingForUnknownSymbolOrVendor() {
        repository.saveIfNewer(price("AAPL", "a", NOW));

        assertThat(repository.find("AAPL", "b")).isEmpty();
        assertThat(repository.find("MSFT", "a")).isEmpty();
        assertThat(repository.findBySymbol("MSFT")).isEmpty();
        assertThat(repository.findByVendor("b")).isEmpty();
    }

    @Test
    void newerPriceReplacesOlderOneFromSameVendor() {
        repository.saveIfNewer(price("AAPL", "a", NOW));
        PublishedMarketData newer = price("AAPL", "a", NOW.plusSeconds(1));

        assertThat(repository.saveIfNewer(newer)).isEqualTo(newer);

        assertThat(repository.findBySymbol("AAPL")).containsExactly(newer);
    }

    @Test
    void olderPriceDoesNotReplaceNewerOneFromSameVendor() {
        PublishedMarketData newer = price("AAPL", "a", NOW);
        repository.saveIfNewer(newer);

        assertThat(repository.saveIfNewer(price("AAPL", "a", NOW.minusSeconds(1)))).isEqualTo(newer);

        assertThat(repository.find("AAPL", "a")).contains(newer);
    }

    @Test
    void laterArrivalWinsWhenTimestampsAreEqual() {
        repository.saveIfNewer(price("AAPL", "a", NOW));
        PublishedMarketData second = price("AAPL", "a", NOW);

        assertThat(repository.saveIfNewer(second)).isSameAs(second);
    }

    @Test
    void keepsOnePricePerVendorForEachSymbol() {
        PublishedMarketData aaplA = price("AAPL", "a", NOW);
        PublishedMarketData aaplB = price("AAPL", "b", NOW.minusSeconds(1));
        PublishedMarketData msftA = price("MSFT", "a", NOW);
        repository.saveIfNewer(aaplA);
        repository.saveIfNewer(aaplB);
        repository.saveIfNewer(msftA);

        assertThat(repository.findBySymbol("AAPL")).containsExactlyInAnyOrder(aaplA, aaplB);
        assertThat(repository.findByVendor("a")).containsExactlyInAnyOrder(aaplA, msftA);
        assertThat(repository.findAll()).containsExactlyInAnyOrder(aaplA, aaplB, msftA);
    }

    @Test
    void deletesAPriceOlderThanTheCutoff() {
        PublishedMarketData other = price("AAPL", "b", NOW);
        repository.saveIfNewer(price("AAPL", "a", NOW));
        repository.saveIfNewer(other);

        repository.deleteIfOlderThan("AAPL", "a", NOW.plusMillis(1));

        assertThat(repository.find("AAPL", "a")).isEmpty();
        assertThat(repository.findBySymbol("AAPL")).containsExactly(other);
    }

    @Test
    void keepsAPriceNotOlderThanTheCutoff() {
        PublishedMarketData price = price("AAPL", "a", NOW);
        repository.saveIfNewer(price);

        // Stands in for a newer price arriving between the caller finding an old one and deleting it
        repository.deleteIfOlderThan("AAPL", "a", NOW);

        assertThat(repository.find("AAPL", "a")).contains(price);
    }

    @Test
    void deletingTheLastPriceForASymbolForgetsTheSymbol() {
        repository.saveIfNewer(price("AAPL", "a", NOW));

        repository.deleteIfOlderThan("AAPL", "a", NOW.plusMillis(1));
        repository.deleteIfOlderThan("MSFT", "a", NOW.plusMillis(1)); // unknown, so nothing happens

        assertThat(repository.findAll()).isEmpty();
        assertThat(((InMemoryPriceRepository) repository).symbolCount()).isZero();
    }

    private static PublishedMarketData price(String symbol, String vendor, Instant timestamp) {
        BigDecimal p = BigDecimal.ONE;
        return new PublishedMarketData(new MarketData(symbol, p, p, p, timestamp), vendor, timestamp);
    }
}

package com.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;

import com.marketdata.domain.MarketData;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.prices.SubscriptionRegistry;
import com.marketdata.store.InMemoryPriceRepository;
import org.junit.jupiter.api.Test;

class MarketDataServiceTest {

    private final MarketDataService service =
            new MarketDataService(new SubscriptionRegistry(), new InMemoryPriceRepository());

    @Test
    void returnsStoredDataBySymbolIgnoringCase() {
        PublishedMarketData aapl = quote("AAPL", "1.00");
        service.put(aapl);

        assertThat(service.get("aapl")).contains(aapl);
    }

    @Test
    void returnsEmptyForUnknownSymbol() {
        assertThat(service.get("NOPE")).isEmpty();
    }

    @Test
    void putReplacesExistingEntryForSymbol() {
        service.put(quote("AAPL", "1.00"));
        PublishedMarketData newer = quote("AAPL", "2.00");
        service.put(newer);

        assertThat(service.getAll()).containsExactly(newer);
    }

    @Test
    void olderPriceDoesNotReplaceNewerOne() {
        Instant now = Instant.now();
        PublishedMarketData newer = quote("AAPL", "2.00", now);
        service.put(newer);

        MarketData stored = service.publish(quote("AAPL", "1.00", now.minusSeconds(1)));

        assertThat(stored).isEqualTo(newer.marketData());
        assertThat(service.get("AAPL")).contains(newer);
    }

    @Test
    void laterArrivalWinsWhenTimestampsAreEqual() {
        Instant now = Instant.now();
        service.put(quote("AAPL", "1.00", now));
        PublishedMarketData second = quote("AAPL", "2.00", now);
        service.put(second);

        assertThat(service.get("AAPL")).contains(second);
    }

    @Test
    void laterReceivedPriceWinsWhenVendorsShareATimestamp() {
        Instant now = Instant.now();
        BigDecimal p = BigDecimal.ONE;
        var receivedLater = new PublishedMarketData(new MarketData("AAPL", p, p, p, now), "a", now.plusMillis(2));
        var receivedEarlier = new PublishedMarketData(new MarketData("AAPL", p, p, p, now), "b", now.plusMillis(1));
        service.put(receivedLater);

        // Stored for its vendor, but not the latest overall
        assertThat(service.put(receivedEarlier)).isEqualTo(receivedLater);

        assertThat(service.get("AAPL")).contains(receivedLater);
        assertThat(service.getAll()).containsExactly(receivedLater);
    }

    @Test
    void keepsLatestPriceFromEachVendor() {
        Instant now = Instant.now();
        PublishedMarketData bloomberg = quote("AAPL", "2.00", now, "bloomberg");
        PublishedMarketData mizuho = quote("AAPL", "1.00", now.minusSeconds(1), "mizuho");
        service.put(bloomberg);
        // Older than the other vendor's price, so stored for this vendor but not as the latest overall.
        assertThat(service.put(mizuho)).isEqualTo(bloomberg);

        assertThat(service.get("AAPL")).contains(bloomberg);
        assertThat(service.get("aapl", "bloomberg")).contains(bloomberg);
        assertThat(service.get("aapl", "mizuho")).contains(mizuho);
        assertThat(service.getAllForSymbol("aapl")).containsExactlyInAnyOrder(bloomberg, mizuho);
        assertThat(service.getAll()).containsExactly(bloomberg);
    }

    @Test
    void olderPriceDoesNotReplaceNewerOneFromSameVendor() {
        Instant now = Instant.now();
        PublishedMarketData newer = quote("AAPL", "2.00", now, "bloomberg");
        service.put(newer);
        service.put(quote("AAPL", "1.00", now.minusSeconds(1), "bloomberg"));

        assertThat(service.getAllForSymbol("AAPL")).containsExactly(newer);
    }

    @Test
    void returnsPricesFromGivenVendorsOnly() {
        Instant now = Instant.now();
        PublishedMarketData a = quote("AAPL", "1.00", now, "a");
        PublishedMarketData b = quote("AAPL", "2.00", now, "b");
        service.put(a);
        service.put(b);
        service.put(quote("AAPL", "3.00", now, "c"));

        assertThat(service.getAllForSymbol("aapl", Set.of("a", "b", "unknown"))).containsExactlyInAnyOrder(a, b);
    }

    @Test
    void returnsEverySymbolFromOneVendor() {
        Instant now = Instant.now();
        PublishedMarketData aapl = quote("AAPL", "1.00", now, "a");
        PublishedMarketData msft = quote("MSFT", "2.00", now, "a");
        service.put(aapl);
        service.put(msft);
        service.put(quote("AAPL", "3.00", now, "b"));
        service.put(quote("IBM", "4.00", now, "b"));

        assertThat(service.getAllForVendor("a")).containsExactlyInAnyOrder(aapl, msft);
    }

    @Test
    void returnsNothingForUnknownSymbolOrVendor() {
        service.put(quote("AAPL", "1.00"));

        assertThat(service.get("AAPL", "unknown")).isEmpty();
        assertThat(service.get("NOPE", "vendor")).isEmpty();
        assertThat(service.getAllForSymbol("NOPE")).isEmpty();
        assertThat(service.getAllForSymbol("NOPE", Set.of("vendor"))).isEmpty();
        assertThat(service.getAllForVendor("unknown")).isEmpty();
    }

    @Test
    void priceExpiresOnceOlderThan30Days() {
        Instant now = Instant.parse("2026-12-10T00:00:00Z");
        MarketDataService service = serviceAt(now);
        PublishedMarketData oldestAllowed = quote("AAPL", "1.00", now.minus(Duration.ofDays(30)));
        service.put(oldestAllowed);
        service.put(quote("MSFT", "1.00", now.minus(Duration.ofDays(30)).minusMillis(1)));

        assertThat(service.get("AAPL")).contains(oldestAllowed);
        assertThat(service.getAll()).containsExactly(oldestAllowed);
        // Repeated, as the first lookup removes the price
        for (int i = 0; i < 2; i++) {
            assertThat(service.get("msft")).isEmpty();
            assertThat(service.get("msft", "vendor")).isEmpty();
            assertThat(service.getAllForSymbol("msft")).isEmpty();
        }
    }

    @Test
    void expiredPriceFromOneVendorDoesNotAffectOthers() {
        Instant now = Instant.parse("2026-12-10T00:00:00Z");
        MarketDataService service = serviceAt(now);
        PublishedMarketData live = quote("AAPL", "1.00", now, "a");
        service.put(live);
        service.put(quote("AAPL", "2.00", now.minus(Duration.ofDays(31)), "b"));

        assertThat(service.get("AAPL")).contains(live);
        assertThat(service.getAllForSymbol("AAPL")).containsExactly(live);
        assertThat(service.getAllForSymbol("AAPL", Set.of("a", "b"))).containsExactly(live);
        assertThat(service.getAllForVendor("b")).isEmpty();
        assertThat(service.get("AAPL", "b")).isEmpty();
    }

    @Test
    void newPriceReplacesExpiredOne() {
        Instant now = Instant.parse("2026-12-10T00:00:00Z");
        MarketDataService service = serviceAt(now);
        service.put(quote("AAPL", "1.00", now.minus(Duration.ofDays(31))));
        assertThat(service.get("AAPL")).isEmpty();
        assertThat(service.get("AAPL", "vendor")).isEmpty();

        PublishedMarketData live = quote("AAPL", "2.00", now);
        service.put(live);

        assertThat(service.get("AAPL")).contains(live);
        assertThat(service.get("AAPL", "vendor")).contains(live);
    }

    @Test
    void rejectsPublishingExpiredPriceAndStoresNothing() {
        Instant now = Instant.now();
        MarketDataService service = serviceAt(now);

        assertThatThrownBy(() -> service.publish(quote("AAPL", "1.00", now.minus(Duration.ofDays(31)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("timestamp is more than 30 days old, so the price has expired");
        assertThat(service.getAllForSymbol("AAPL")).isEmpty();
    }

    @Test
    void publishesPriceExactly30DaysOld() {
        Instant now = Instant.now();
        MarketDataService service = serviceAt(now);
        PublishedMarketData oldestAllowed = quote("AAPL", "1.00", now.minus(Duration.ofDays(30)));

        assertThat(service.publish(oldestAllowed)).isEqualTo(oldestAllowed.marketData());
    }

    private static MarketDataService serviceAt(Instant now) {
        return new MarketDataService(new SubscriptionRegistry(), new InMemoryPriceRepository(),
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private static PublishedMarketData quote(String symbol, String price) {
        return quote(symbol, price, Instant.now());
    }

    private static PublishedMarketData quote(String symbol, String price, Instant timestamp) {
        return quote(symbol, price, timestamp, "vendor");
    }

    private static PublishedMarketData quote(String symbol, String price, Instant timestamp, String vendor) {
        BigDecimal p = new BigDecimal(price);
        return new PublishedMarketData(new MarketData(symbol, p, p, p, timestamp), vendor, timestamp);
    }
}

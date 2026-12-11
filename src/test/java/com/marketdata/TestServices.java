package com.marketdata;

import java.time.Clock;

import com.marketdata.prices.SubscriptionRegistry;
import com.marketdata.store.InMemoryPriceRepository;

/** Creates services for tests in other packages, which can't use their constructors. */
public final class TestServices {

    private TestServices() {
    }

    public static MarketDataService marketDataService(SubscriptionRegistry registry) {
        return new MarketDataService(registry, new InMemoryPriceRepository());
    }

    public static MarketDataService marketDataService(SubscriptionRegistry registry, Clock clock) {
        return new MarketDataService(registry, new InMemoryPriceRepository(), clock);
    }
}

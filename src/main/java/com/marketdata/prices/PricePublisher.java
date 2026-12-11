package com.marketdata.prices;

import com.marketdata.domain.MarketData;
import com.marketdata.domain.PublishedMarketData;

/** The inbound side of the cache, used by connectors that receive prices. */
public interface PricePublisher {

    /**
     * Stores a price received from a connector, unless the cache already has a newer one.
     *
     * @return the price now in the cache for that symbol, which is the existing one if it was newer
     * @throws IllegalArgumentException if the price has already expired, in which case nothing is stored
     */
    MarketData publish(PublishedMarketData data);
}

package com.marketdata.store;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

import com.marketdata.domain.PublishedMarketData;

/**
 * Stores the latest price from each vendor for each symbol. This is the only place prices are kept, so
 * a database can be used by implementing this; nothing else needs to change.
 *
 * <p>Knows nothing about expiry or subscribers: those rules belong to the
 * {@link com.marketdata.MarketDataService}. Symbols passed in must already be normalised, as
 * {@link com.marketdata.domain.MarketData} does. Implementations must be thread safe.
 */
public interface PriceRepository {

    /**
     * Saves the price, unless the one stored from the same vendor for the same symbol has a later
     * timestamp. If the timestamps are equal, the new price replaces the old one.
     *
     * @return the price now stored for that vendor and symbol, which is the existing one if it was newer
     */
    PublishedMarketData saveIfNewer(PublishedMarketData price);

    Optional<PublishedMarketData> find(String symbol, String vendor);

    /** Returns the price from each vendor that has one for the symbol. */
    Collection<PublishedMarketData> findBySymbol(String symbol);

    /** Returns the vendor's price for each symbol it has one for. */
    Collection<PublishedMarketData> findByVendor(String vendor);

    Collection<PublishedMarketData> findAll();

    /**
     * Deletes the price from a vendor for a symbol, but only if its timestamp is still before the
     * cutoff, so that a newer price saved since the caller looked is kept. Does nothing if there is none.
     */
    void deleteIfOlderThan(String symbol, String vendor, Instant cutoff);
}

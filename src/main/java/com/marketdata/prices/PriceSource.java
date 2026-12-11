package com.marketdata.prices;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;

import com.marketdata.domain.PublishedMarketData;

/**
 * Read-only access to the latest prices in the cache, used by connectors that distribute prices. To
 * receive prices as they are published, see {@link SubscriptionRegistry#subscribe}.
 */
public interface PriceSource {

    /**
     * Returns the latest price for a symbol, ignoring case, or empty if there is none or it has expired.
     */
    Optional<PublishedMarketData> get(String symbol);

    /**
     * Returns the latest price for a symbol from one vendor, or empty if there is none or it has expired.
     * Only the symbol ignores case.
     */
    Optional<PublishedMarketData> get(String symbol, String vendor);

    /**
     * Returns a vendor's latest price for each symbol it has published, leaving out any that have
     * expired. Looks at every symbol.
     */
    Collection<PublishedMarketData> getAllForVendor(String vendor);

    /** Returns the latest price for a symbol from each vendor that has one, leaving out any expired. */
    Collection<PublishedMarketData> getAllForSymbol(String symbol);

    /**
     * Returns the latest price for a symbol from each of the given vendors, leaving out any without one
     * and any expired.
     */
    Collection<PublishedMarketData> getAllForSymbol(String symbol, Set<String> vendors);

    /**
     * Whether a price is too old to be returned by any lookup, going by its own timestamp. Does not look
     * at the cache.
     */
    boolean isExpired(PublishedMarketData price);

    /** Returns the latest price for each symbol, whichever vendor it came from, leaving out any expired. */
    Collection<PublishedMarketData> getAll();

}

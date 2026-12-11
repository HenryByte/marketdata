package com.marketdata.store;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.marketdata.domain.PublishedMarketData;
import org.springframework.stereotype.Repository;

/**
 * Keeps prices in memory, in a map of symbol to a map of vendor to price. Every change to a symbol's
 * vendor map is made inside {@code compute} on the outer map, so a map being removed as empty can't
 * gain a price at the same moment.
 */
@Repository
public class InMemoryPriceRepository implements PriceRepository {

    private final Map<String, Map<String, PublishedMarketData>> bySymbolAndVendor = new ConcurrentHashMap<>();

    @Override
    public PublishedMarketData saveIfNewer(PublishedMarketData price) {
        String symbol = price.marketData().symbol();
        PublishedMarketData[] stored = new PublishedMarketData[1];
        bySymbolAndVendor.compute(symbol, (key, prices) -> {
            Map<String, PublishedMarketData> map = prices == null ? new ConcurrentHashMap<>() : prices;
            stored[0] = map.merge(price.vendor(), price, InMemoryPriceRepository::newer);
            return map;
        });
        return stored[0];
    }

    /** Returns the price with the later timestamp, or the incoming one if they are equal. */
    private static PublishedMarketData newer(PublishedMarketData current, PublishedMarketData incoming) {
        return incoming.marketData().timestamp().isBefore(current.marketData().timestamp()) ? current : incoming;
    }

    @Override
    public Optional<PublishedMarketData> find(String symbol, String vendor) {
        return Optional.ofNullable(bySymbolAndVendor.getOrDefault(symbol, Map.of()).get(vendor));
    }

    @Override
    public Collection<PublishedMarketData> findBySymbol(String symbol) {
        return List.copyOf(bySymbolAndVendor.getOrDefault(symbol, Map.of()).values());
    }

    @Override
    public Collection<PublishedMarketData> findByVendor(String vendor) {
        return bySymbolAndVendor.values().stream()
                .map(prices -> prices.get(vendor))
                .filter(Objects::nonNull)
                .toList();
    }

    @Override
    public Collection<PublishedMarketData> findAll() {
        return bySymbolAndVendor.values().stream().flatMap(prices -> prices.values().stream()).toList();
    }

    @Override
    public void deleteIfOlderThan(String symbol, String vendor, Instant cutoff) {
        bySymbolAndVendor.computeIfPresent(symbol, (key, prices) -> {
            prices.computeIfPresent(vendor,
                    (v, price) -> price.marketData().timestamp().isBefore(cutoff) ? null : price);
            return prices.isEmpty() ? null : prices;
        });
    }

    /** How many symbols have a map, so tests can check that empty ones are removed. */
    int symbolCount() {
        return bySymbolAndVendor.size();
    }
}

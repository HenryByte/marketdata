package com.marketdata;

import static com.marketdata.domain.MarketData.normaliseSymbol;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.maxBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.marketdata.domain.MarketData;
import com.marketdata.domain.PriceEvent;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.prices.PricePublisher;
import com.marketdata.prices.PriceSource;
import com.marketdata.prices.SubscriptionRegistry;
import com.marketdata.store.PriceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * The cache: the rules for which prices are current, on top of a {@link PriceRepository} that stores the
 * latest price from each vendor for each symbol. The latest price for a symbol is worked out from those.
 *
 * <p>Prices older than {@link #MAX_AGE} are never returned, but are only removed when a lookup finds
 * them, after which they are treated as never having existed. As only the latest prices are kept, those
 * never looked up can't build up without limit.
 */
@Service
public class MarketDataService implements PricePublisher, PriceSource {

    /** How old a price can be, going by its own timestamp rather than when it was received. */
    static final Duration MAX_AGE = Duration.ofDays(30);

    /**
     * Which of two prices for a symbol is the latest: the later timestamp, then the later arrival, then
     * the vendor name, so that there is always exactly one.
     */
    private static final Comparator<PublishedMarketData> LATEST = Comparator
            .comparing((PublishedMarketData price) -> price.marketData().timestamp())
            .thenComparing(PublishedMarketData::receivedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(PublishedMarketData::vendor);

    private final SubscriptionRegistry registry;
    private final PriceRepository repository;
    private final Clock clock;

    @Autowired
    MarketDataService(SubscriptionRegistry registry, PriceRepository repository) {
        this(registry, repository, Clock.systemUTC());
    }

    MarketDataService(SubscriptionRegistry registry, PriceRepository repository, Clock clock) {
        this.registry = registry;
        this.repository = repository;
        this.clock = clock;
    }

    @Override
    public MarketData publish(PublishedMarketData data) {
        if (isExpired(data)) {
            // Would be treated as never having existed, so reject it rather than store or send it
            throw new IllegalArgumentException(
                    "timestamp is more than " + MAX_AGE.toDays() + " days old, so the price has expired");
        }
        PublishedMarketData latest = put(data);
        registry.dispatch(new PriceEvent(data, latest == data));
        return latest.marketData();
    }

    /**
     * Stores a price as the latest from its vendor, unless the cache already has a newer one from that
     * vendor. Unlike {@link #publish}, subscribers are not told, so this is only for loading initial prices.
     * Synchronized so that the latest price returned is the one this price was compared against.
     *
     * @return the latest price now in the cache for that symbol, which may be from another vendor
     */
    public synchronized PublishedMarketData put(PublishedMarketData data) {
        repository.saveIfNewer(data);
        return repository.findBySymbol(data.marketData().symbol()).stream().max(LATEST).orElseThrow();
    }

    @Override
    public Optional<PublishedMarketData> get(String symbol) {
        return unexpired(repository.findBySymbol(normaliseSymbol(symbol))).stream().max(LATEST);
    }

    @Override
    public Optional<PublishedMarketData> get(String symbol, String vendor) {
        return repository.find(normaliseSymbol(symbol), vendor).filter(this::keepIfUnexpired);
    }

    @Override
    public Collection<PublishedMarketData> getAllForSymbol(String symbol) {
        return unexpired(repository.findBySymbol(normaliseSymbol(symbol)));
    }

    @Override
    public Collection<PublishedMarketData> getAllForSymbol(String symbol, Set<String> vendors) {
        return unexpired(repository.findBySymbol(normaliseSymbol(symbol)).stream()
                .filter(price -> vendors.contains(price.vendor()))
                .toList());
    }

    @Override
    public Collection<PublishedMarketData> getAllForVendor(String vendor) {
        return unexpired(repository.findByVendor(vendor));
    }

    @Override
    public Collection<PublishedMarketData> getAll() {
        return unexpired(repository.findAll()).stream()
                .collect(groupingBy(price -> price.marketData().symbol(), maxBy(LATEST)))
                .values().stream()
                .flatMap(Optional::stream)
                .toList();
    }

    @Override
    public boolean isExpired(PublishedMarketData price) {
        return price.marketData().timestamp().isBefore(clock.instant().minus(MAX_AGE));
    }

    /** Leaves out, and deletes, any prices that have expired. All lookups must go through this. */
    private List<PublishedMarketData> unexpired(Collection<PublishedMarketData> prices) {
        return prices.stream().filter(this::keepIfUnexpired).toList();
    }

    /**
     * @return whether the price is still current; if not, it is deleted, unless a newer one has just
     * replaced it, which the repository checks
     */
    private boolean keepIfUnexpired(PublishedMarketData price) {
        if (!isExpired(price)) {
            return true;
        }
        repository.deleteIfOlderThan(price.marketData().symbol(), price.vendor(), clock.instant().minus(MAX_AGE));
        return false;
    }
}

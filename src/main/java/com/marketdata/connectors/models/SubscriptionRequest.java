package com.marketdata.connectors.models;

import java.util.List;
import java.util.stream.Stream;

import com.marketdata.domain.Topic;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A message from a subscriber, changing which prices it receives: the latest for each symbol from any
 * vendor, everything from each vendor, or if both are given, each of the symbols from each of the vendors.
 *
 * @param symbols null if not restricted by symbol
 * @param vendors null if not restricted by vendor
 */
public record SubscriptionRequest(Action action, List<String> symbols, List<String> vendors) {

    public enum Action {
        @JsonProperty("subscribe") SUBSCRIBE,
        @JsonProperty("unsubscribe") UNSUBSCRIBE
    }

    /** @throws IllegalArgumentException if a field is missing or has no usable values */
    public SubscriptionRequest {
        if (action == null) {
            throw new IllegalArgumentException("action is required");
        }
        if (symbols == null && vendors == null) {
            throw new IllegalArgumentException("symbols or vendors is required");
        }
        // An empty list is rejected, as treating it as unrestricted would send far more than was meant.
        if (isEmptyOrHasBlank(symbols)) {
            throw new IllegalArgumentException("symbols must list at least one symbol, none of them blank");
        }
        if (isEmptyOrHasBlank(vendors)) {
            throw new IllegalArgumentException("vendors must list at least one vendor, none of them blank");
        }
    }

    /** The topics requested, which may contain duplicates. Lazy, as there is one for every combination. */
    public Stream<Topic> topics() {
        if (vendors == null) {
            return symbols.stream().map(Topic.ForSymbol::new);
        }
        if (symbols == null) {
            return vendors.stream().map(Topic.ForVendor::new);
        }
        return vendors.stream().flatMap(vendor ->
                symbols.stream().map(symbol -> new Topic.ForSourceAndSymbol(vendor, symbol)));
    }

    private static boolean isEmptyOrHasBlank(List<String> values) {
        return values != null
                && (values.isEmpty() || values.stream().anyMatch(value -> value == null || value.isBlank()));
    }
}

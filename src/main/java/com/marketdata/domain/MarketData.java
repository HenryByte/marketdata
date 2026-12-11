package com.marketdata.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;

/** A price snapshot for a single instrument. All fields are required, and the symbol is normalised. */
public record MarketData(
        String symbol,
        BigDecimal bid,
        BigDecimal ask,
        BigDecimal last,
        Instant timestamp) {

    /** @throws IllegalArgumentException if a required field is missing */
    public MarketData {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("symbol is required");
        }
        if (bid == null || ask == null || last == null || timestamp == null) {
            throw new IllegalArgumentException("bid, ask, last and timestamp are required");
        }
        symbol = normaliseSymbol(symbol);
    }

    /** Returns the form of a symbol used to look it up, so that case and outer spaces don't matter. */
    public static String normaliseSymbol(String symbol) {
        return symbol.trim().toUpperCase(Locale.ROOT);
    }
}

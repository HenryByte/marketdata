package com.marketdata.connectors.models;

import java.math.BigDecimal;
import java.time.Instant;

import com.marketdata.domain.MarketData;
import com.marketdata.domain.PublishedMarketData;

/** A price as sent to clients: the published fields, plus who published it and when it was received. */
public record PriceMessage(
        String symbol,
        String vendor,
        BigDecimal bid,
        BigDecimal ask,
        BigDecimal last,
        Instant timestamp,
        Instant receivedAt) {

    public static PriceMessage of(PublishedMarketData price) {
        MarketData data = price.marketData();
        return new PriceMessage(data.symbol(), price.vendor(), data.bid(), data.ask(), data.last(),
                data.timestamp(), price.receivedAt());
    }
}

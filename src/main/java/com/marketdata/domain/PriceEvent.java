package com.marketdata.domain;

/**
 * A price that has been published.
 *
 * @param current whether it is now the latest for its symbol, i.e. false if the cache already had a newer price
 *                from any vendor
 */
public record PriceEvent(PublishedMarketData price, boolean current) {
}

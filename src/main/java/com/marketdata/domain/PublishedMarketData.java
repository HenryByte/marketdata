package com.marketdata.domain;

import java.time.Instant;

public record PublishedMarketData(MarketData marketData, String vendor, Instant receivedAt) { }

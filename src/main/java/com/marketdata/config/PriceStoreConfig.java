package com.marketdata.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

@ConfigurationProperties("marketdata")
public record PriceStoreConfig(
        Path priceSnapshotDir,
        Path priceJournalDir
) {
}

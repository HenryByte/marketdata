package com.marketdata.domain;

import java.util.Set;

public sealed interface Topic {

    Topic ALL_PRICES = new AllPrices();

    record AllPrices() implements Topic {
    }

    record ForSymbol(String symbol) implements Topic {
        public ForSymbol {
            symbol = MarketData.normaliseSymbol(symbol);
        }
    }

    record ForVendor(String vendor) implements Topic {
    }

    record ForSourceAndSymbol(String vendor, String symbol) implements Topic {
        public ForSourceAndSymbol {
            symbol = MarketData.normaliseSymbol(symbol);
        }
    }

    /** Every topic whose subscribers should receive this price. */
    static Set<Topic> of(PublishedMarketData price) {
        return Set.of(
                ALL_PRICES,
                new ForSymbol(price.marketData().symbol()),
                new ForVendor(price.vendor()),
                new ForSourceAndSymbol(price.vendor(), price.marketData().symbol())
        );
    }
}

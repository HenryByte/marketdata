package com.marketdata.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class MarketDataTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " "})
    void requiresSymbol(String symbol) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new MarketData(symbol, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, Instant.EPOCH))
                .withMessage("symbol is required");
    }

    @ParameterizedTest
    @CsvSource({",1,1", "1,,1", "1,1,"})
    void requiresBidAskAndLast(BigDecimal bid, BigDecimal ask, BigDecimal last) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new MarketData("IBM", bid, ask, last, Instant.EPOCH))
                .withMessage("bid, ask, last and timestamp are required");
    }

    @Test
    void requiresTimestamp() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new MarketData("IBM", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, null))
                .withMessage("bid, ask, last and timestamp are required");
    }

    @Test
    void normalisesSymbol() {
        assertThat(new MarketData(" ibm ", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, Instant.EPOCH).symbol())
                .isEqualTo("IBM");
    }
}

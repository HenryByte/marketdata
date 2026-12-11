package com.marketdata.connectors;

import tools.jackson.databind.exc.ValueInstantiationException;

/** Turns JSON deserialization failures into messages suitable for clients. */
public final class PriceErrors {

    private PriceErrors() {
    }

    /**
     * Returns the validation message if the record being read rejected the values itself (Jackson
     * wraps exceptions thrown by its constructor), otherwise {@code fallback}.
     */
    static String describe(Throwable failure, String fallback) {
        return failure instanceof ValueInstantiationException
                && failure.getCause() instanceof IllegalArgumentException invalid
                ? invalid.getMessage()
                : fallback;
    }
}

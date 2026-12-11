package com.marketdata.prices;

import com.marketdata.domain.PriceEvent;

/** Receives published prices. See {@link PriceSource#subscribe}. */
@FunctionalInterface
public interface PriceListener {

    /** Called for one price at a time, on a thread used only by this listener, so it may block. */
    void onPrice(PriceEvent event);
}

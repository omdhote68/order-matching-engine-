package com.omdhote.matching;

import java.util.List;
import java.util.OptionalLong;

/** A read-only copy of the best price levels of one order book. Both lists are sorted best price first. */
public record BookSnapshot(String symbol, List<Level> bids, List<Level> asks) {

    /** Total quantity and number of orders resting at one price. */
    public record Level(long price, long quantity, int orders) {
    }

    public OptionalLong bestBid() {
        return bids.isEmpty() ? OptionalLong.empty() : OptionalLong.of(bids.get(0).price());
    }

    public OptionalLong bestAsk() {
        return asks.isEmpty() ? OptionalLong.empty() : OptionalLong.of(asks.get(0).price());
    }

    public OptionalLong spread() {
        if (bids.isEmpty() || asks.isEmpty()) return OptionalLong.empty();
        return OptionalLong.of(asks.get(0).price() - bids.get(0).price());
    }
}

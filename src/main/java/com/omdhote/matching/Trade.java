package com.omdhote.matching;

import java.time.Instant;

/**
 * One execution between a buy order and a sell order. The price is always the price of the order that was
 * already resting on the book (the "maker"); {@code aggressor} is the side of the incoming order (the "taker").
 */
public record Trade(long tradeId, String symbol, long buyOrderId, long sellOrderId,
                    long price, long quantity, Side aggressor, Instant time) {
}

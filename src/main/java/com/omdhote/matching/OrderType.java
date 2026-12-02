package com.omdhote.matching;

public enum OrderType {
    /** Trades only at the given price or better; any unfilled rest may stay on the book. */
    LIMIT,
    /** Trades at the best available prices until filled or the book runs out. */
    MARKET
}

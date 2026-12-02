package com.omdhote.matching;

public enum TimeInForce {
    /** Good till cancelled: unfilled quantity rests on the book. */
    GTC,
    /** Immediate or cancel: fill what is possible now, cancel the rest. */
    IOC,
    /** Fill or kill: fill the whole quantity immediately or do nothing. */
    FOK
}

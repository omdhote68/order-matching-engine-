package com.omdhote.matching;

public enum OrderStatus {
    /** Resting on the book, nothing filled yet. */
    NEW,
    /** Some quantity filled; the rest is still resting on the book. */
    PARTIALLY_FILLED,
    /** Completely filled. */
    FILLED,
    /** Not (fully) filled and no longer on the book: cancelled by the user, or the unfilled part of a
     *  market / IOC order, or a FOK order that could not be filled in full. */
    CANCELLED,
    /** Invalid request; it never reached the book. */
    REJECTED
}

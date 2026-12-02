package com.omdhote.matching;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Prices are stored as whole cents in a {@code long}. Floating point cannot represent most decimal prices
 * exactly, which would make "equal price" comparisons unreliable in a matching engine.
 */
public final class Prices {
    private Prices() {
    }

    /** Parses "150.25" into 15025. At most two decimals are allowed. */
    public static long parse(String text) {
        try {
            BigDecimal value = new BigDecimal(text.trim());
            return value.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
        } catch (ArithmeticException | NumberFormatException | NullPointerException e) {
            throw new IllegalArgumentException("invalid price '" + text + "' (use at most 2 decimals)");
        }
    }

    /** Formats 15025 as "150.25". */
    public static String format(long cents) {
        long abs = Math.abs(cents);
        return (cents < 0 ? "-" : "") + (abs / 100) + "." + String.format("%02d", abs % 100);
    }
}

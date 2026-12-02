package com.omdhote.matching;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PricesTest {

    @Test
    public void parsesDecimalPricesIntoCents() {
        assertEquals(15025, Prices.parse("150.25"));
        assertEquals(15020, Prices.parse("150.2"));
        assertEquals(15000, Prices.parse("150"));
        assertEquals(5, Prices.parse("0.05"));
        assertEquals(15025, Prices.parse("  150.25 "));
    }

    @Test
    public void formatsCentsAsDecimalPrices() {
        assertEquals("150.25", Prices.format(15025));
        assertEquals("150.20", Prices.format(15020));
        assertEquals("0.05", Prices.format(5));
        assertEquals("100.00", Prices.format(10000));
        assertEquals("-1.50", Prices.format(-150));
    }

    @Test
    public void parseAndFormatRoundTrip() {
        for (String price : new String[]{"0.01", "9.99", "100.00", "12345.67"}) {
            assertEquals(price, Prices.format(Prices.parse(price)));
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsMoreThanTwoDecimals() {
        Prices.parse("150.255");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsText() {
        Prices.parse("abc");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNull() {
        Prices.parse(null);
    }
}

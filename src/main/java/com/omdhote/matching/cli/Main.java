package com.omdhote.matching.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringReader;

/**
 * Usage:
 * <pre>
 *   java -cp out com.omdhote.matching.cli.Main          interactive prompt
 *   java -cp out com.omdhote.matching.cli.Main --demo   scripted walk-through
 * </pre>
 */
public final class Main {
    static final String DEMO_SCRIPT = String.join("\n",
            "# Three sellers queue up; the two at 150.25 arrived in this order: #2 then #3",
            "SELL AAPL 100 150.30",
            "SELL AAPL 200 150.25",
            "SELL AAPL 150 150.25",
            "BUY AAPL 50 150.10",
            "BOOK AAPL",
            "# A buyer willing to pay 150.25 trades with order #2 first (price-time priority)",
            "BUY AAPL 250 150.25",
            "BOOK AAPL",
            "# A market order takes whatever is best, then cancels what it could not fill",
            "MARKET BUY AAPL 300",
            "BOOK AAPL",
            "# IOC: fills what it can right now and never rests; here nothing is for sale below 150.00",
            "SELL AAPL 120 150.40",
            "BUY AAPL 100 150.00 IOC",
            "# FOK: all or nothing. Only 120 are for sale, so asking for 200 does nothing",
            "BUY AAPL 200 150.40 FOK",
            "BUY AAPL 120 150.40 FOK",
            "CANCEL 4",
            "BOOK AAPL",
            "TRADES",
            "QUIT");

    private Main() {
    }

    public static void main(String[] args) throws IOException {
        Cli cli = new Cli(System.out);
        if (args.length > 0 && args[0].equalsIgnoreCase("--demo")) {
            cli.run(new BufferedReader(new StringReader(DEMO_SCRIPT)), false, true);
            return;
        }
        System.out.println("Order Matching Engine. Type HELP for commands, QUIT to exit.");
        cli.run(new BufferedReader(new InputStreamReader(System.in)), true, false);
    }
}

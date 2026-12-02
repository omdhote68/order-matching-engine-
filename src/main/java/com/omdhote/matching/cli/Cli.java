package com.omdhote.matching.cli;

import com.omdhote.matching.BookSnapshot;
import com.omdhote.matching.MatchingEngine;
import com.omdhote.matching.OrderRequest;
import com.omdhote.matching.Prices;
import com.omdhote.matching.Side;
import com.omdhote.matching.SubmitResult;
import com.omdhote.matching.TimeInForce;
import com.omdhote.matching.Trade;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Text front end for the engine: reads one command per line and prints the result. */
public final class Cli {
    static final String HELP = String.join(System.lineSeparator(),
            "Commands (not case sensitive):",
            "  BUY  <symbol> <qty> <price> [GTC|IOC|FOK]   limit buy   e.g. BUY AAPL 100 150.25",
            "  SELL <symbol> <qty> <price> [GTC|IOC|FOK]   limit sell",
            "  MARKET <BUY|SELL> <symbol> <qty> [IOC|FOK]  market order",
            "  CANCEL <orderId>                            cancel a resting order",
            "  BOOK <symbol> [depth]                       show the order book (default depth 5)",
            "  TRADES [n]                                  show the last n trades (default 10)",
            "  HELP, QUIT");

    private final MatchingEngine engine = new MatchingEngine();
    private final List<Trade> tradeLog = new ArrayList<>();
    private final PrintStream out;

    public Cli(PrintStream out) {
        this.out = out;
        engine.addTradeListener(trade -> {
            tradeLog.add(trade);
            out.println("  TRADE #" + trade.tradeId() + " " + trade.symbol() + " " + trade.quantity()
                    + " @ " + Prices.format(trade.price())
                    + "  (buy order " + trade.buyOrderId() + ", sell order " + trade.sellOrderId() + ")");
        });
    }

    /**
     * Reads commands until end of input or QUIT.
     *
     * @param prompt print "> " before each command (interactive use)
     * @param echo   print each command before its output (used by the demo)
     */
    public void run(BufferedReader in, boolean prompt, boolean echo) throws IOException {
        while (true) {
            if (prompt) {
                out.print("> ");
                out.flush();
            }
            String line = in.readLine();
            if (line == null) {
                break;
            }
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (echo) {
                out.println("> " + line);
            }
            if (!handle(line)) {
                break;
            }
        }
    }

    /** Runs one command. Returns false when the user asked to quit. */
    boolean handle(String line) {
        String[] t = line.split("\\s+");
        String command = t[0].toUpperCase(Locale.ROOT);
        try {
            switch (command) {
                case "BUY", "SELL" -> limit(Side.valueOf(command), t, 1);
                case "LIMIT" -> limit(parseSide(arg(t, 1, "side")), t, 2);
                case "MARKET" -> market(t);
                case "CANCEL" -> cancel(t);
                case "BOOK" -> book(t);
                case "TRADES" -> trades(t);
                case "HELP" -> out.println(HELP);
                case "QUIT", "EXIT" -> {
                    return false;
                }
                default -> out.println("  Unknown command '" + t[0] + "'. Type HELP.");
            }
        } catch (IllegalArgumentException e) {
            out.println("  Error: " + e.getMessage());
        }
        return true;
    }

    // BUY/SELL <symbol> <qty> <price> [tif]   (first = index of the symbol token)
    private void limit(Side side, String[] t, int first) {
        String symbol = arg(t, first, "symbol");
        long qty = parseLong(arg(t, first + 1, "quantity"), "quantity");
        long price = Prices.parse(arg(t, first + 2, "price"));
        TimeInForce tif = t.length > first + 3 ? parseTif(t[first + 3]) : TimeInForce.GTC;
        report(engine.submit(OrderRequest.limit(symbol, side, price, qty, tif)));
    }

    private void market(String[] t) {
        Side side = parseSide(arg(t, 1, "side"));
        String symbol = arg(t, 2, "symbol");
        long qty = parseLong(arg(t, 3, "quantity"), "quantity");
        TimeInForce tif = t.length > 4 ? parseTif(t[4]) : TimeInForce.IOC;
        report(engine.submit(OrderRequest.market(symbol, side, qty, tif)));
    }

    private void cancel(String[] t) {
        long id = parseLong(arg(t, 1, "order id"), "order id");
        out.println(engine.cancel(id)
                ? "  Order " + id + " cancelled."
                : "  Order " + id + " is not on the book (unknown, filled or already cancelled).");
    }

    private void book(String[] t) {
        String symbol = arg(t, 1, "symbol");
        int depth = t.length > 2 ? (int) parseLong(t[2], "depth") : 5;
        BookSnapshot snap = engine.snapshot(symbol, depth);
        out.println("  " + snap.symbol() + " order book");
        if (snap.bids().isEmpty() && snap.asks().isEmpty()) {
            out.println("    (empty)");
            return;
        }
        List<BookSnapshot.Level> asks = new ArrayList<>(snap.asks());
        Collections.reverse(asks); // highest ask on top, so the best prices meet in the middle
        for (BookSnapshot.Level level : asks) {
            out.println(levelLine("ASK", level));
        }
        out.println(snap.spread().isPresent()
                ? "    ---- spread " + Prices.format(snap.spread().getAsLong()) + " ----"
                : "    ----------------");
        for (BookSnapshot.Level level : snap.bids()) {
            out.println(levelLine("BID", level));
        }
    }

    private static String levelLine(String label, BookSnapshot.Level level) {
        return String.format(Locale.ROOT, "    %s %10s  x %6d  (%d order%s)", label, Prices.format(level.price()),
                level.quantity(), level.orders(), level.orders() == 1 ? "" : "s");
    }

    private void trades(String[] t) {
        int n = t.length > 1 ? (int) parseLong(t[1], "count") : 10;
        int from = Math.max(0, tradeLog.size() - n);
        if (tradeLog.isEmpty()) {
            out.println("  No trades yet.");
        }
        for (Trade trade : tradeLog.subList(from, tradeLog.size())) {
            out.println("  #" + trade.tradeId() + " " + trade.symbol() + " " + trade.quantity() + " @ "
                    + Prices.format(trade.price()) + "  aggressor " + trade.aggressor());
        }
    }

    private void report(SubmitResult r) {
        if (r.isRejected()) {
            out.println("  Rejected: " + r.rejectReason());
            return;
        }
        out.println("  Order " + r.orderId() + " " + r.status() + "  filled " + r.filledQuantity()
                + ", resting " + r.restingQuantity());
    }

    private static String arg(String[] t, int index, String name) {
        if (index >= t.length) {
            throw new IllegalArgumentException("missing " + name + ". Type HELP.");
        }
        return t[index];
    }

    private static long parseLong(String text, String name) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a whole number, got '" + text + "'");
        }
    }

    private static Side parseSide(String text) {
        return switch (text.toUpperCase(Locale.ROOT)) {
            case "BUY" -> Side.BUY;
            case "SELL" -> Side.SELL;
            default -> throw new IllegalArgumentException("side must be BUY or SELL, got '" + text + "'");
        };
    }

    private static TimeInForce parseTif(String text) {
        try {
            return TimeInForce.valueOf(text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("time in force must be GTC, IOC or FOK, got '" + text + "'");
        }
    }
}

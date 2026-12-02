package com.omdhote.matching;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * The order book of one symbol, with price-time priority:
 * <ul>
 *   <li>the best price trades first (highest bid, lowest ask);</li>
 *   <li>at the same price, the order that arrived first trades first;</li>
 *   <li>trades happen at the price of the order already on the book.</li>
 * </ul>
 * Each side is a TreeMap of price -> PriceLevel, so the best price is found in O(log P) for P price levels.
 * This class is NOT thread safe: {@link MatchingEngine} locks the book around every call.
 */
final class OrderBook {
    private final String symbol;
    private final TreeMap<Long, PriceLevel> bids = new TreeMap<>(Comparator.<Long>reverseOrder());
    private final TreeMap<Long, PriceLevel> asks = new TreeMap<>();
    /** Resting orders by id, so a cancel does not need to search the book. */
    private final Map<Long, Order> resting = new HashMap<>();

    OrderBook(String symbol) {
        this.symbol = symbol;
    }

    /** Matches the incoming order against the book and returns the trades it caused. */
    List<Trade> submit(Order in, LongSupplier tradeIds) {
        List<Trade> trades = new ArrayList<>();

        // Fill-or-kill: check up front so that a failed FOK leaves the book completely untouched.
        if (in.timeInForce() == TimeInForce.FOK && availableLiquidity(in) < in.quantity()) {
            in.setStatus(OrderStatus.CANCELLED);
            return trades;
        }

        TreeMap<Long, PriceLevel> opposite = in.side() == Side.BUY ? asks : bids;
        while (in.remainingQuantity() > 0 && !opposite.isEmpty()) {
            PriceLevel level = opposite.firstEntry().getValue();
            if (!crosses(in, level.price())) {
                break;
            }
            while (in.remainingQuantity() > 0 && !level.isEmpty()) {
                Order maker = level.first();
                long qty = Math.min(in.remainingQuantity(), maker.remainingQuantity());
                in.fill(qty);
                level.onFill(maker, qty);
                if (maker.remainingQuantity() == 0) {
                    maker.setStatus(OrderStatus.FILLED);
                    resting.remove(maker.id());
                } else {
                    maker.setStatus(OrderStatus.PARTIALLY_FILLED);
                }
                long buyId = in.side() == Side.BUY ? in.id() : maker.id();
                long sellId = in.side() == Side.SELL ? in.id() : maker.id();
                trades.add(new Trade(tradeIds.getAsLong(), symbol, buyId, sellId,
                        level.price(), qty, in.side(), Instant.now()));
            }
            if (level.isEmpty()) {
                opposite.remove(level.price());
            }
        }

        if (in.remainingQuantity() == 0) {
            in.setStatus(OrderStatus.FILLED);
        } else if (in.type() == OrderType.LIMIT && in.timeInForce() == TimeInForce.GTC) {
            addToBook(in);
            in.setStatus(in.filledQuantity() > 0 ? OrderStatus.PARTIALLY_FILLED : OrderStatus.NEW);
        } else {
            in.setStatus(OrderStatus.CANCELLED); // unfilled rest of a market / IOC order
        }
        return trades;
    }

    /** Removes a resting order. Returns false if it is not on this book (unknown, filled or already cancelled). */
    boolean cancel(long orderId) {
        Order order = resting.remove(orderId);
        if (order == null) {
            return false;
        }
        TreeMap<Long, PriceLevel> side = order.side() == Side.BUY ? bids : asks;
        PriceLevel level = side.get(order.price());
        level.remove(order);
        if (level.isEmpty()) {
            side.remove(order.price());
        }
        order.setStatus(OrderStatus.CANCELLED);
        return true;
    }

    OptionalLong bestBid() {
        return bids.isEmpty() ? OptionalLong.empty() : OptionalLong.of(bids.firstKey());
    }

    OptionalLong bestAsk() {
        return asks.isEmpty() ? OptionalLong.empty() : OptionalLong.of(asks.firstKey());
    }

    BookSnapshot snapshot(int depth) {
        return new BookSnapshot(symbol, levels(bids, depth), levels(asks, depth));
    }

    /** Throws IllegalStateException if the book is in an inconsistent state. Used by tests and the simulation. */
    void verifyInvariants() {
        int orderCount = 0;
        for (TreeMap<Long, PriceLevel> side : List.of(bids, asks)) {
            for (Map.Entry<Long, PriceLevel> entry : side.entrySet()) {
                PriceLevel level = entry.getValue();
                if (level.isEmpty()) fail("empty price level kept at " + entry.getKey());
                if (level.price() != entry.getKey()) fail("level stored under the wrong price");
                long sum = 0;
                for (Order order : level.orders()) {
                    if (order.price() != level.price()) fail("order " + order.id() + " is in the wrong level");
                    if (order.remainingQuantity() <= 0) fail("order " + order.id() + " has nothing left");
                    if (order.status() != OrderStatus.NEW && order.status() != OrderStatus.PARTIALLY_FILLED) {
                        fail("order " + order.id() + " on the book has status " + order.status());
                    }
                    if (resting.get(order.id()) != order) fail("order " + order.id() + " missing from the index");
                    sum += order.remainingQuantity();
                    orderCount++;
                }
                if (sum != level.totalQuantity()) fail("level " + entry.getKey() + " quantity is out of sync");
            }
        }
        if (orderCount != resting.size()) fail("index holds " + resting.size() + " orders, book holds " + orderCount);
        if (!bids.isEmpty() && !asks.isEmpty() && bids.firstKey() >= asks.firstKey()) {
            fail("book is crossed: bid " + bids.firstKey() + " >= ask " + asks.firstKey());
        }
    }

    private void fail(String message) {
        throw new IllegalStateException(symbol + ": " + message);
    }

    private void addToBook(Order order) {
        TreeMap<Long, PriceLevel> side = order.side() == Side.BUY ? bids : asks;
        side.computeIfAbsent(order.price(), PriceLevel::new).add(order);
        resting.put(order.id(), order);
    }

    private static boolean crosses(Order in, long levelPrice) {
        if (in.type() == OrderType.MARKET) {
            return true;
        }
        return in.side() == Side.BUY ? levelPrice <= in.price() : levelPrice >= in.price();
    }

    /** Quantity the incoming order could trade right now (stops counting once the order is covered). */
    private long availableLiquidity(Order in) {
        TreeMap<Long, PriceLevel> opposite = in.side() == Side.BUY ? asks : bids;
        long available = 0;
        for (PriceLevel level : opposite.values()) {
            if (!crosses(in, level.price())) {
                break;
            }
            available += level.totalQuantity();
            if (available >= in.quantity()) {
                break;
            }
        }
        return available;
    }

    private static List<BookSnapshot.Level> levels(TreeMap<Long, PriceLevel> side, int depth) {
        List<BookSnapshot.Level> result = new ArrayList<>();
        for (PriceLevel level : side.values()) {
            if (result.size() >= depth) {
                break;
            }
            result.add(new BookSnapshot.Level(level.price(), level.totalQuantity(), level.orderCount()));
        }
        return result;
    }
}

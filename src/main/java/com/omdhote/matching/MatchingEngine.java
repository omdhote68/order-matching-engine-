package com.omdhote.matching;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Public entry point: validates orders, routes them to the order book of their symbol and reports trades.
 *
 * <p>Thread safety: books of different symbols run in parallel; orders for the same symbol are processed one
 * at a time under that book's lock, so every order sees a consistent book and trades happen in a clear order.
 * Trade listeners are called while that lock is held, so they should be quick and must not call back into the
 * engine.
 */
public final class MatchingEngine {
    private final ConcurrentHashMap<String, OrderBook> books = new ConcurrentHashMap<>();
    private final AtomicLong orderIds = new AtomicLong();
    private final AtomicLong tradeIds = new AtomicLong();
    private final List<Consumer<Trade>> listeners = new CopyOnWriteArrayList<>();

    public void addTradeListener(Consumer<Trade> listener) {
        listeners.add(listener);
    }

    public SubmitResult submit(OrderRequest request) {
        String error = request.validate();
        if (error != null) {
            return SubmitResult.rejected(error);
        }
        String symbol = normalise(request.symbol());
        OrderBook book = books.computeIfAbsent(symbol, OrderBook::new);
        long id = orderIds.incrementAndGet();
        Order order = new Order(id, symbol, request.side(), request.type(), request.timeInForce(),
                request.price(), request.quantity());

        synchronized (book) {
            List<Trade> trades = book.submit(order, tradeIds::incrementAndGet);
            for (Trade trade : trades) {
                notifyListeners(trade);
            }
            OrderStatus status = order.status();
            boolean onBook = status == OrderStatus.NEW || status == OrderStatus.PARTIALLY_FILLED;
            return new SubmitResult(id, status, order.filledQuantity(),
                    onBook ? order.remainingQuantity() : 0, null, List.copyOf(trades));
        }
    }

    /**
     * Cancels a resting order. Returns false if no such order is on any book (unknown id, already filled or
     * already cancelled). Order ids are unique across symbols, so the books are simply tried in turn.
     */
    public boolean cancel(long orderId) {
        for (OrderBook book : books.values()) {
            synchronized (book) {
                if (book.cancel(orderId)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The best {@code depth} price levels on each side of a symbol's book. */
    public BookSnapshot snapshot(String symbol, int depth) {
        String normalised = normalise(symbol);
        OrderBook book = books.get(normalised);
        if (book == null) {
            return new BookSnapshot(normalised, List.of(), List.of());
        }
        synchronized (book) {
            return book.snapshot(depth);
        }
    }

    public Set<String> symbols() {
        return new TreeSet<>(books.keySet());
    }

    /** Checks every book for inconsistencies; throws IllegalStateException on the first problem. */
    public void verifyInvariants() {
        for (OrderBook book : new ArrayList<>(books.values())) {
            synchronized (book) {
                book.verifyInvariants();
            }
        }
    }

    private void notifyListeners(Trade trade) {
        for (Consumer<Trade> listener : listeners) {
            try {
                listener.accept(trade);
            } catch (RuntimeException e) { // a broken listener must not corrupt matching
                System.err.println("trade listener failed: " + e);
            }
        }
    }

    private static String normalise(String symbol) {
        return symbol.trim().toUpperCase(Locale.ROOT);
    }
}

package com.omdhote.matching;

import java.util.Collection;
import java.util.LinkedHashMap;

/**
 * All resting orders at one price. A LinkedHashMap keeps arrival order (time priority) and still lets us
 * remove an order from the middle in O(1) when it is cancelled.
 */
final class PriceLevel {
    private final long price;
    private final LinkedHashMap<Long, Order> orders = new LinkedHashMap<>();
    private long totalQuantity;

    PriceLevel(long price) {
        this.price = price;
    }

    long price() { return price; }
    long totalQuantity() { return totalQuantity; }
    int orderCount() { return orders.size(); }
    boolean isEmpty() { return orders.isEmpty(); }
    Collection<Order> orders() { return orders.values(); }

    void add(Order order) {
        orders.put(order.id(), order);
        totalQuantity += order.remainingQuantity();
    }

    /** The order that has waited longest at this price. */
    Order first() {
        return orders.values().iterator().next();
    }

    /** Fills a resting order by qty and drops it from the level when nothing is left. */
    void onFill(Order resting, long qty) {
        resting.fill(qty);
        totalQuantity -= qty;
        if (resting.remainingQuantity() == 0) {
            orders.remove(resting.id());
        }
    }

    /** Removes a resting order (cancel). */
    void remove(Order order) {
        if (orders.remove(order.id()) != null) {
            totalQuantity -= order.remainingQuantity();
        }
    }
}

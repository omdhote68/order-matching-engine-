package com.omdhote.matching;

/**
 * An order inside the engine. Fields that change while matching are only modified by the order book, and only
 * while holding that book's lock, so outside code should treat this class as read-only.
 */
public final class Order {
    private final long id;
    private final String symbol;
    private final Side side;
    private final OrderType type;
    private final TimeInForce timeInForce;
    private final long price;
    private final long quantity;
    private long filled;
    private OrderStatus status = OrderStatus.NEW;

    Order(long id, String symbol, Side side, OrderType type, TimeInForce timeInForce, long price, long quantity) {
        this.id = id;
        this.symbol = symbol;
        this.side = side;
        this.type = type;
        this.timeInForce = timeInForce;
        this.price = price;
        this.quantity = quantity;
    }

    public long id() { return id; }
    public String symbol() { return symbol; }
    public Side side() { return side; }
    public OrderType type() { return type; }
    public TimeInForce timeInForce() { return timeInForce; }
    public long price() { return price; }
    public long quantity() { return quantity; }
    public long filledQuantity() { return filled; }
    public long remainingQuantity() { return quantity - filled; }
    public OrderStatus status() { return status; }

    void fill(long qty) {
        if (qty <= 0 || qty > remainingQuantity()) {
            throw new IllegalStateException("cannot fill " + qty + " of order " + id + " (remaining "
                    + remainingQuantity() + ")");
        }
        filled += qty;
    }

    void setStatus(OrderStatus status) {
        this.status = status;
    }

    @Override
    public String toString() {
        return "Order#" + id + " " + side + " " + symbol + " " + quantity
                + (type == OrderType.LIMIT ? " @ " + Prices.format(price) : " MARKET")
                + " " + timeInForce + " [" + status + ", filled " + filled + "]";
    }
}

package com.omdhote.matching;

/**
 * What a client sends to the engine. Price is in cents (see {@link Prices}); it is ignored for market orders.
 */
public record OrderRequest(String symbol, Side side, OrderType type, TimeInForce timeInForce,
                           long price, long quantity) {

    public static OrderRequest limit(String symbol, Side side, long price, long quantity) {
        return new OrderRequest(symbol, side, OrderType.LIMIT, TimeInForce.GTC, price, quantity);
    }

    public static OrderRequest limit(String symbol, Side side, long price, long quantity, TimeInForce tif) {
        return new OrderRequest(symbol, side, OrderType.LIMIT, tif, price, quantity);
    }

    public static OrderRequest market(String symbol, Side side, long quantity) {
        return new OrderRequest(symbol, side, OrderType.MARKET, TimeInForce.IOC, 0, quantity);
    }

    public static OrderRequest market(String symbol, Side side, long quantity, TimeInForce tif) {
        return new OrderRequest(symbol, side, OrderType.MARKET, tif, 0, quantity);
    }

    /** Returns null when the request is valid, otherwise the reason it is not. */
    public String validate() {
        if (symbol == null || symbol.isBlank()) return "symbol is required";
        if (side == null) return "side is required";
        if (type == null) return "order type is required";
        if (timeInForce == null) return "time in force is required";
        if (quantity <= 0) return "quantity must be positive";
        if (type == OrderType.LIMIT && price <= 0) return "limit price must be positive";
        if (type == OrderType.MARKET && timeInForce == TimeInForce.GTC) {
            return "market orders must be IOC or FOK (they cannot rest on the book)";
        }
        return null;
    }
}

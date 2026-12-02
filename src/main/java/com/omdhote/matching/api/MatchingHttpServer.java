package com.omdhote.matching.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omdhote.matching.BookSnapshot;
import com.omdhote.matching.MatchingEngine;
import com.omdhote.matching.OrderRequest;
import com.omdhote.matching.OrderStatus;
import com.omdhote.matching.OrderType;
import com.omdhote.matching.Prices;
import com.omdhote.matching.Side;
import com.omdhote.matching.SubmitResult;
import com.omdhote.matching.TimeInForce;
import com.omdhote.matching.Trade;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MatchingHttpServer implements AutoCloseable {
    private static final int MAX_REQUEST_BYTES = 64 * 1024;
    private static final int MAX_BOOK_DEPTH = 100;
    private static final int MAX_TRADE_LIMIT = 1000;
    private static final int MAX_RECORDED_TRADES = 10_000;

    private final MatchingEngine engine;
    private final HttpServer server;
    private final ExecutorService executor;
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final ConcurrentSkipListMap<Long, Trade> trades = new ConcurrentSkipListMap<>();

    public MatchingHttpServer(MatchingEngine engine, int port) throws IOException {
        this.engine = Objects.requireNonNull(engine, "engine");
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        executor = Executors.newFixedThreadPool(Math.max(2,
                Math.min(16, Runtime.getRuntime().availableProcessors())));
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        engine.addTradeListener(trade -> {
            trades.put(trade.tradeId(), trade);
            while (trades.size() > MAX_RECORDED_TRADES) {
                trades.pollFirstEntry();
            }
        });
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            dispatch(exchange);
        } catch (ApiException e) {
            sendJson(exchange, e.status, new ErrorResponse(e.getMessage()));
        } catch (JsonProcessingException e) {
            sendJson(exchange, 400, new ErrorResponse("request body must be valid JSON"));
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, new ErrorResponse(e.getMessage()));
        } catch (RuntimeException e) {
            System.err.println("HTTP request failed: " + e);
            sendJson(exchange, 500, new ErrorResponse("internal server error"));
        } finally {
            exchange.close();
        }
    }

    private void dispatch(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (path.equals("/") || path.equals("/index.html")) {
            requireMethod(method, "GET");
            serveFrontend(exchange);
        } else if (path.equals("/health")) {
            requireMethod(method, "GET");
            sendJson(exchange, 200, new HealthResponse("ok"));
        } else if (path.equals("/symbols")) {
            requireMethod(method, "GET");
            sendJson(exchange, 200, new SymbolsResponse(new ArrayList<>(engine.symbols())));
        } else if (path.equals("/orders")) {
            requireMethod(method, "POST");
            submitOrder(exchange);
        } else if (path.startsWith("/orders/")) {
            requireMethod(method, "DELETE");
            cancelOrder(exchange, path.substring("/orders/".length()));
        } else if (path.startsWith("/books/")) {
            requireMethod(method, "GET");
            getBook(exchange, path.substring("/books/".length()));
        } else if (path.equals("/trades")) {
            requireMethod(method, "GET");
            getTrades(exchange);
        } else {
            sendJson(exchange, 404, new ErrorResponse("endpoint not found"));
        }
    }

    private void serveFrontend(HttpExchange exchange) throws IOException {
        try (InputStream page = MatchingHttpServer.class.getResourceAsStream("/static/index.html")) {
            if (page == null) {
                throw new IOException("frontend resource /static/index.html is missing");
            }
            byte[] bytes = page.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; "
                            + "connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private void submitOrder(HttpExchange exchange) throws IOException {
        JsonNode body = readJsonObject(exchange);
        String symbol = requiredText(body, "symbol");
        Side side = enumValue(requiredText(body, "side"), Side.class, "side");
        OrderType type = enumValue(requiredText(body, "type"), OrderType.class, "type");
        long quantity = requiredLong(body, "quantity");

        TimeInForce defaultTif = type == OrderType.MARKET ? TimeInForce.IOC : TimeInForce.GTC;
        TimeInForce tif = optionalText(body, "timeInForce")
                .map(value -> enumValue(value, TimeInForce.class, "timeInForce"))
                .orElse(defaultTif);

        OrderRequest request;
        if (type == OrderType.LIMIT) {
            long price = requiredPrice(body, "price");
            request = OrderRequest.limit(symbol, side, price, quantity, tif);
        } else {
            request = OrderRequest.market(symbol, side, quantity, tif);
        }

        SubmitResult result = engine.submit(request);
        sendJson(exchange, result.status() == OrderStatus.REJECTED ? 422 : 201, orderView(result));
    }

    private void cancelOrder(HttpExchange exchange, String rawId) throws IOException {
        long orderId;
        try {
            orderId = Long.parseLong(rawId);
        } catch (NumberFormatException e) {
            throw new ApiException(400, "order id must be a whole number");
        }
        if (orderId <= 0) {
            throw new ApiException(400, "order id must be positive");
        }
        boolean cancelled = engine.cancel(orderId);
        sendJson(exchange, cancelled ? 200 : 404, new CancelResponse(orderId, cancelled));
    }

    private void getBook(HttpExchange exchange, String symbol) throws IOException {
        if (symbol.isBlank() || symbol.contains("/")) {
            throw new ApiException(400, "symbol is required");
        }
        int depth = queryInt(exchange, "depth", 5, MAX_BOOK_DEPTH);
        BookSnapshot snapshot = engine.snapshot(URLDecoder.decode(symbol, StandardCharsets.UTF_8), depth);
        sendJson(exchange, 200, bookView(snapshot));
    }

    private void getTrades(HttpExchange exchange) throws IOException {
        int limit = queryInt(exchange, "limit", 100, MAX_TRADE_LIMIT);
        List<Trade> latest = new ArrayList<>(trades.descendingMap().values().stream().limit(limit).toList());
        Collections.reverse(latest);
        sendJson(exchange, 200, new TradesResponse(latest.stream().map(MatchingHttpServer::tradeView).toList()));
    }

    private int queryInt(HttpExchange exchange, String name, int fallback, int maximum) {
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null || query.isBlank()) {
            return fallback;
        }
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
            if (key.equals(name)) {
                String value = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
                try {
                    int parsed = Integer.parseInt(value);
                    if (parsed < 1 || parsed > maximum) {
                        throw new ApiException(400, name + " must be between 1 and " + maximum);
                    }
                    return parsed;
                } catch (NumberFormatException e) {
                    throw new ApiException(400, name + " must be a whole number");
                }
            }
        }
        return fallback;
    }

    private JsonNode readJsonObject(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
        if (bytes.length > MAX_REQUEST_BYTES) {
            throw new ApiException(413, "request body is too large");
        }
        if (bytes.length == 0) {
            throw new ApiException(400, "request body is required");
        }
        JsonNode body = mapper.readTree(bytes);
        if (body == null || !body.isObject()) {
            throw new ApiException(400, "request body must be a JSON object");
        }
        return body;
    }

    private static String requiredText(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new ApiException(400, field + " is required and must be a string");
        }
        return value.textValue().trim();
    }

    private static java.util.Optional<String> optionalText(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || value.isNull()) {
            return java.util.Optional.empty();
        }
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new ApiException(400, field + " must be a non-empty string");
        }
        return java.util.Optional.of(value.textValue().trim());
    }

    private static long requiredLong(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new ApiException(400, field + " must be a whole number");
        }
        return value.longValue();
    }

    private static long requiredPrice(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || (!value.isTextual() && !value.isNumber())) {
            throw new ApiException(400, field + " is required and must be a decimal price");
        }
        try {
            return Prices.parse(value.asText());
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, e.getMessage());
        }
    }

    private static <E extends Enum<E>> E enumValue(String value, Class<E> type, String field) {
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "invalid " + field + " '" + value + "'");
        }
    }

    private static void requireMethod(String actual, String expected) {
        if (!actual.equals(expected)) {
            throw new ApiException(405, "method not allowed");
        }
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static OrderResponse orderView(SubmitResult result) {
        return new OrderResponse(result.orderId(), result.status(), result.filledQuantity(), result.restingQuantity(),
                result.rejectReason(), result.trades().stream().map(MatchingHttpServer::tradeView).toList());
    }

    private static BookResponse bookView(BookSnapshot snapshot) {
        return new BookResponse(snapshot.symbol(), snapshot.bids().stream().map(MatchingHttpServer::levelView).toList(),
                snapshot.asks().stream().map(MatchingHttpServer::levelView).toList(),
                snapshot.bestBid().isPresent() ? Prices.format(snapshot.bestBid().getAsLong()) : null,
                snapshot.bestAsk().isPresent() ? Prices.format(snapshot.bestAsk().getAsLong()) : null,
                snapshot.spread().isPresent() ? Prices.format(snapshot.spread().getAsLong()) : null);
    }

    private static LevelResponse levelView(BookSnapshot.Level level) {
        return new LevelResponse(Prices.format(level.price()), level.quantity(), level.orders());
    }

    private static TradeResponse tradeView(Trade trade) {
        return new TradeResponse(trade.tradeId(), trade.symbol(), trade.buyOrderId(), trade.sellOrderId(),
                Prices.format(trade.price()), trade.quantity(), trade.aggressor(), trade.time().toString());
    }

    public record HealthResponse(String status) {
    }

    public record SymbolsResponse(List<String> symbols) {
    }

    public record OrderResponse(long orderId, OrderStatus status, long filledQuantity, long restingQuantity,
                                String rejectReason, List<TradeResponse> trades) {
    }

    public record CancelResponse(long orderId, boolean cancelled) {
    }

    public record BookResponse(String symbol, List<LevelResponse> bids, List<LevelResponse> asks,
                               String bestBid, String bestAsk, String spread) {
    }

    public record LevelResponse(String price, long quantity, int orders) {
    }

    public record TradesResponse(List<TradeResponse> trades) {
    }

    public record TradeResponse(long tradeId, String symbol, long buyOrderId, long sellOrderId,
                                String price, long quantity, Side aggressor, String time) {
    }

    public record ErrorResponse(String error) {
    }

    private static final class ApiException extends RuntimeException {
        private final int status;

        private ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}

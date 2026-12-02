package com.omdhote.matching.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omdhote.matching.MatchingEngine;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MatchingHttpServerTest {
    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper mapper = new ObjectMapper();
    private MatchingHttpServer server;
    private URI baseUri;

    @Before
    public void startServer() throws IOException {
        server = new MatchingHttpServer(new MatchingEngine(), 0);
        server.start();
        baseUri = URI.create("http://127.0.0.1:" + server.port());
    }

    @After
    public void stopServer() {
        server.close();
    }

    @Test
    public void submitsOrdersAndReturnsBookAndTrades() throws Exception {
        HttpResponse<String> resting = post("/orders",
                "{\"symbol\":\"AAPL\",\"side\":\"SELL\",\"type\":\"LIMIT\",\"quantity\":10,\"price\":\"150.25\"}");
        assertEquals(201, resting.statusCode());
        assertEquals("NEW", json(resting).get("status").asText());

        HttpResponse<String> filled = post("/orders",
                "{\"symbol\":\"AAPL\",\"side\":\"BUY\",\"type\":\"LIMIT\",\"quantity\":4,\"price\":\"150.25\"}");
        assertEquals(201, filled.statusCode());
        assertEquals("FILLED", json(filled).get("status").asText());
        assertEquals("150.25", json(filled).get("trades").get(0).get("price").asText());

        HttpResponse<String> book = get("/books/AAPL");
        assertEquals(200, book.statusCode());
        assertEquals(6, json(book).get("asks").get(0).get("quantity").asInt());
        assertEquals("150.25", json(book).get("bestAsk").asText());

        HttpResponse<String> trades = get("/trades?limit=1");
        assertEquals(200, trades.statusCode());
        assertEquals(1, json(trades).get("trades").size());
        assertEquals(4, json(trades).get("trades").get(0).get("quantity").asInt());
    }

    @Test
    public void validatesRequestsAndCancelsRestingOrders() throws Exception {
        HttpResponse<String> invalid = post("/orders",
                "{\"symbol\":\"AAPL\",\"side\":\"BUY\",\"type\":\"LIMIT\",\"quantity\":0,\"price\":\"10.00\"}");
        assertEquals(422, invalid.statusCode());
        assertTrue(json(invalid).get("rejectReason").asText().contains("quantity must be positive"));

        HttpResponse<String> created = post("/orders",
                "{\"symbol\":\"AAPL\",\"side\":\"BUY\",\"type\":\"LIMIT\",\"quantity\":3,\"price\":\"10.00\"}");
        long orderId = json(created).get("orderId").asLong();

        HttpResponse<String> cancelled = client.send(HttpRequest.newBuilder(baseUri.resolve("/orders/" + orderId))
                        .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, cancelled.statusCode());
        assertTrue(json(cancelled).get("cancelled").asBoolean());

        HttpResponse<String> malformed = post("/orders", "{");
        assertEquals(400, malformed.statusCode());
    }

    @Test
    public void servesHealthAndRejectsUnsupportedMethods() throws Exception {
        HttpResponse<String> health = get("/health");
        assertEquals(200, health.statusCode());
        assertEquals("ok", json(health).get("status").asText());

        HttpResponse<String> frontend = get("/");
        assertEquals(200, frontend.statusCode());
        assertTrue(frontend.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        assertTrue(frontend.body().contains("Matchline"));

        HttpResponse<String> wrongMethod = client.send(HttpRequest.newBuilder(baseUri.resolve("/health"))
                        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, wrongMethod.statusCode());
    }

    private HttpResponse<String> post(String path, String json) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(baseUri.resolve(path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(baseUri.resolve(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode json(HttpResponse<String> response) throws IOException {
        return mapper.readTree(response.body());
    }
}

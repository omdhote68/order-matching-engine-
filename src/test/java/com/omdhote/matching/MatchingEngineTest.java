package com.omdhote.matching;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class MatchingEngineTest {
    private static final String SYM = "AAPL";

    private MatchingEngine engine;
    private List<Trade> trades;

    @Before
    public void setUp() {
        engine = new MatchingEngine();
        trades = new ArrayList<>();
        engine.addTradeListener(trades::add);
    }

    // ---------- helpers ----------
    private static long px(String price) {
        return Prices.parse(price);
    }

    private SubmitResult limit(Side side, String price, long qty) {
        return engine.submit(OrderRequest.limit(SYM, side, px(price), qty));
    }

    private SubmitResult limit(Side side, String price, long qty, TimeInForce tif) {
        return engine.submit(OrderRequest.limit(SYM, side, px(price), qty, tif));
    }

    private BookSnapshot book() {
        return engine.snapshot(SYM, 100);
    }

    // ---------- resting and matching ----------
    @Test
    public void limitOrderRestsWhenNothingToMatch() {
        SubmitResult r = limit(Side.BUY, "100.00", 10);

        assertEquals(OrderStatus.NEW, r.status());
        assertEquals(0, r.filledQuantity());
        assertEquals(10, r.restingQuantity());
        assertTrue(r.trades().isEmpty());
        assertEquals(List.of(new BookSnapshot.Level(10000, 10, 1)), book().bids());
        assertTrue(book().asks().isEmpty());
    }

    @Test
    public void exactMatchFillsBothOrders() {
        SubmitResult sell = limit(Side.SELL, "100.00", 10);
        SubmitResult buy = limit(Side.BUY, "100.00", 10);

        assertEquals(OrderStatus.FILLED, buy.status());
        assertEquals(1, buy.trades().size());
        Trade t = buy.trades().get(0);
        assertEquals(10000, t.price());
        assertEquals(10, t.quantity());
        assertEquals(buy.orderId(), t.buyOrderId());
        assertEquals(sell.orderId(), t.sellOrderId());
        assertEquals(Side.BUY, t.aggressor());
        assertTrue(book().bids().isEmpty());
        assertTrue(book().asks().isEmpty());
    }

    @Test
    public void tradeExecutesAtTheRestingOrdersPrice() {
        limit(Side.SELL, "100.00", 5);
        SubmitResult buy = limit(Side.BUY, "105.00", 5); // willing to pay more, but gets the better price

        assertEquals(10000, buy.trades().get(0).price());
    }

    @Test
    public void sellerAlsoTradesAtTheRestingBidPrice() {
        limit(Side.BUY, "105.00", 5);
        SubmitResult sell = limit(Side.SELL, "100.00", 5);

        assertEquals(10500, sell.trades().get(0).price());
        assertEquals(Side.SELL, sell.trades().get(0).aggressor());
    }

    @Test
    public void betterPriceIsMatchedFirst() {
        limit(Side.SELL, "101.00", 5);
        SubmitResult cheap = limit(Side.SELL, "100.00", 5);

        SubmitResult buy = limit(Side.BUY, "101.00", 5);

        assertEquals(1, buy.trades().size());
        assertEquals(cheap.orderId(), buy.trades().get(0).sellOrderId());
        assertEquals(10000, buy.trades().get(0).price());
        assertEquals(List.of(new BookSnapshot.Level(10100, 5, 1)), book().asks());
    }

    @Test
    public void earlierOrderAtTheSamePriceIsMatchedFirst() {
        SubmitResult first = limit(Side.SELL, "100.00", 5);
        limit(Side.SELL, "100.00", 5);

        SubmitResult buy = limit(Side.BUY, "100.00", 5);

        assertEquals(first.orderId(), buy.trades().get(0).sellOrderId());
        assertEquals(List.of(new BookSnapshot.Level(10000, 5, 1)), book().asks());
    }

    @Test
    public void incomingOrderSweepsSeveralPriceLevels() {
        limit(Side.SELL, "100.00", 5);
        limit(Side.SELL, "101.00", 5);
        limit(Side.SELL, "102.00", 5);

        SubmitResult buy = limit(Side.BUY, "102.00", 12);

        assertEquals(OrderStatus.FILLED, buy.status());
        assertEquals(3, buy.trades().size());
        assertEquals(10000, buy.trades().get(0).price());
        assertEquals(5, buy.trades().get(0).quantity());
        assertEquals(10100, buy.trades().get(1).price());
        assertEquals(5, buy.trades().get(1).quantity());
        assertEquals(10200, buy.trades().get(2).price());
        assertEquals(2, buy.trades().get(2).quantity());
        assertEquals(List.of(new BookSnapshot.Level(10200, 3, 1)), book().asks());
    }

    @Test
    public void partialFillLeavesTheRemainderOnTheBook() {
        limit(Side.SELL, "100.00", 4);

        SubmitResult buy = limit(Side.BUY, "100.00", 10);

        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.status());
        assertEquals(4, buy.filledQuantity());
        assertEquals(6, buy.restingQuantity());
        assertEquals(List.of(new BookSnapshot.Level(10000, 6, 1)), book().bids());
        assertTrue(book().asks().isEmpty());
    }

    @Test
    public void partiallyFilledRestingOrderKeepsItsPlaceInTheQueue() {
        SubmitResult first = limit(Side.SELL, "100.00", 10);
        SubmitResult second = limit(Side.SELL, "100.00", 10);

        limit(Side.BUY, "100.00", 4);                      // takes 4 from the first order
        SubmitResult buy = limit(Side.BUY, "100.00", 8);   // 6 more from the first, then 2 from the second

        assertEquals(first.orderId(), buy.trades().get(0).sellOrderId());
        assertEquals(6, buy.trades().get(0).quantity());
        assertEquals(second.orderId(), buy.trades().get(1).sellOrderId());
        assertEquals(2, buy.trades().get(1).quantity());
    }

    @Test
    public void ordersThatDoNotCrossDoNotTrade() {
        limit(Side.SELL, "101.00", 5);
        SubmitResult buy = limit(Side.BUY, "100.00", 5);

        assertEquals(OrderStatus.NEW, buy.status());
        assertTrue(trades.isEmpty());
        assertEquals(100, book().spread().getAsLong());
    }

    // ---------- order types ----------
    @Test
    public void marketOrderTakesWhatIsAvailableAndCancelsTheRest() {
        limit(Side.SELL, "100.00", 3);

        SubmitResult buy = engine.submit(OrderRequest.market(SYM, Side.BUY, 10));

        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(3, buy.filledQuantity());
        assertEquals(0, buy.restingQuantity());
        assertEquals(1, buy.trades().size());
        assertTrue(book().asks().isEmpty());
        assertTrue(book().bids().isEmpty()); // the market order must never rest
    }

    @Test
    public void marketOrderOnAnEmptyBookTradesNothing() {
        SubmitResult r = engine.submit(OrderRequest.market(SYM, Side.SELL, 10));

        assertEquals(OrderStatus.CANCELLED, r.status());
        assertEquals(0, r.filledQuantity());
        assertTrue(r.trades().isEmpty());
    }

    @Test
    public void marketOrderFullyFilledIsFilled() {
        limit(Side.SELL, "100.00", 5);
        limit(Side.SELL, "101.00", 5);

        SubmitResult buy = engine.submit(OrderRequest.market(SYM, Side.BUY, 8));

        assertEquals(OrderStatus.FILLED, buy.status());
        assertEquals(8, buy.filledQuantity());
    }

    @Test
    public void iocOrderFillsWhatItCanAndNeverRests() {
        limit(Side.SELL, "100.00", 3);

        SubmitResult buy = limit(Side.BUY, "100.00", 10, TimeInForce.IOC);

        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(3, buy.filledQuantity());
        assertEquals(0, buy.restingQuantity());
        assertTrue(book().bids().isEmpty());
    }

    @Test
    public void fokOrderIsKilledWhenLiquidityIsInsufficient() {
        limit(Side.SELL, "100.00", 3);

        SubmitResult buy = limit(Side.BUY, "100.00", 5, TimeInForce.FOK);

        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(0, buy.filledQuantity());
        assertTrue(buy.trades().isEmpty());
        assertEquals(List.of(new BookSnapshot.Level(10000, 3, 1)), book().asks()); // book untouched
    }

    @Test
    public void fokOnlyCountsLiquidityWithinItsLimitPrice() {
        limit(Side.SELL, "100.00", 3);
        limit(Side.SELL, "105.00", 3);

        SubmitResult buy = limit(Side.BUY, "101.00", 5, TimeInForce.FOK); // only 3 are within 101.00

        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertTrue(trades.isEmpty());
    }

    @Test
    public void fokOrderIsFilledWhenLiquidityIsSufficient() {
        limit(Side.SELL, "100.00", 3);
        limit(Side.SELL, "101.00", 3);

        SubmitResult buy = limit(Side.BUY, "101.00", 5, TimeInForce.FOK);

        assertEquals(OrderStatus.FILLED, buy.status());
        assertEquals(2, buy.trades().size());
        assertEquals(List.of(new BookSnapshot.Level(10100, 1, 1)), book().asks());
    }

    // ---------- cancel ----------
    @Test
    public void cancelRemovesARestingOrder() {
        SubmitResult r = limit(Side.BUY, "100.00", 5);

        assertTrue(engine.cancel(r.orderId()));
        assertTrue(book().bids().isEmpty());
        assertFalse(engine.cancel(r.orderId())); // second cancel finds nothing
    }

    @Test
    public void filledOrUnknownOrdersCannotBeCancelled() {
        SubmitResult sell = limit(Side.SELL, "100.00", 5);
        limit(Side.BUY, "100.00", 5);

        assertFalse(engine.cancel(sell.orderId()));
        assertFalse(engine.cancel(999));
    }

    @Test
    public void cancelKeepsOtherOrdersAtTheSamePrice() {
        SubmitResult first = limit(Side.BUY, "100.00", 5);
        SubmitResult second = limit(Side.BUY, "100.00", 7);

        assertTrue(engine.cancel(first.orderId()));
        assertEquals(List.of(new BookSnapshot.Level(10000, 7, 1)), book().bids());

        SubmitResult sell = limit(Side.SELL, "100.00", 7);
        assertEquals(second.orderId(), sell.trades().get(0).buyOrderId());
    }

    // ---------- validation ----------
    @Test
    public void invalidOrdersAreRejected() {
        List<OrderRequest> bad = List.of(
                OrderRequest.limit(SYM, Side.BUY, px("100.00"), 0),
                OrderRequest.limit(SYM, Side.BUY, px("100.00"), -5),
                OrderRequest.limit(SYM, Side.BUY, 0, 10),
                OrderRequest.limit(SYM, Side.BUY, -100, 10),
                OrderRequest.limit("  ", Side.BUY, px("100.00"), 10),
                OrderRequest.limit(null, Side.BUY, px("100.00"), 10),
                OrderRequest.limit(SYM, null, px("100.00"), 10),
                new OrderRequest(SYM, Side.BUY, OrderType.MARKET, TimeInForce.GTC, 0, 10));

        for (OrderRequest request : bad) {
            SubmitResult r = engine.submit(request);
            assertTrue("should be rejected: " + request, r.isRejected());
            assertEquals(0, r.orderId());
            assertNotNull(r.rejectReason());
        }
        assertTrue(engine.symbols().isEmpty()); // rejected orders never create a book
    }

    // ---------- books and market data ----------
    @Test
    public void symbolsHaveSeparateBooks() {
        limit(Side.SELL, "100.00", 5);

        SubmitResult other = engine.submit(OrderRequest.limit("MSFT", Side.BUY, px("100.00"), 5));

        assertTrue(other.trades().isEmpty());
        assertEquals(OrderStatus.NEW, other.status());
    }

    @Test
    public void symbolsAreCaseInsensitive() {
        engine.submit(OrderRequest.limit("aapl", Side.SELL, px("100.00"), 5));

        SubmitResult buy = engine.submit(OrderRequest.limit(" AAPL ", Side.BUY, px("100.00"), 5));

        assertEquals(1, buy.trades().size());
    }

    @Test
    public void depthAggregatesLevelsBestPriceFirst() {
        limit(Side.BUY, "100.00", 5);
        limit(Side.BUY, "100.00", 3);
        limit(Side.BUY, "99.00", 2);
        limit(Side.SELL, "102.00", 6);
        limit(Side.SELL, "101.00", 4);

        BookSnapshot snap = engine.snapshot(SYM, 10);

        assertEquals(List.of(new BookSnapshot.Level(10000, 8, 2), new BookSnapshot.Level(9900, 2, 1)), snap.bids());
        assertEquals(List.of(new BookSnapshot.Level(10100, 4, 1), new BookSnapshot.Level(10200, 6, 1)), snap.asks());
        assertEquals(10000, snap.bestBid().getAsLong());
        assertEquals(10100, snap.bestAsk().getAsLong());
        assertEquals(100, snap.spread().getAsLong());
        assertEquals(1, engine.snapshot(SYM, 1).bids().size());
    }

    @Test
    public void snapshotOfUnknownSymbolIsEmpty() {
        BookSnapshot snap = engine.snapshot("NOPE", 5);

        assertTrue(snap.bids().isEmpty() && snap.asks().isEmpty());
        assertFalse(snap.spread().isPresent());
    }

    // ---------- trade reporting ----------
    @Test
    public void listenersReceiveEveryTradeInExecutionOrder() {
        limit(Side.SELL, "100.00", 5);
        limit(Side.SELL, "101.00", 5);
        limit(Side.BUY, "101.00", 10);

        assertEquals(2, trades.size());
        assertEquals(10000, trades.get(0).price());
        assertEquals(10100, trades.get(1).price());
        assertTrue(trades.get(0).tradeId() < trades.get(1).tradeId());
    }

    @Test
    public void aFailingListenerDoesNotBreakMatching() {
        engine.addTradeListener(t -> {
            throw new RuntimeException("boom");
        });
        limit(Side.SELL, "100.00", 5);

        SubmitResult buy = limit(Side.BUY, "100.00", 5);

        assertEquals(OrderStatus.FILLED, buy.status());
        assertEquals(1, trades.size()); // the healthy listener still got the trade
    }

    // ---------- invariants ----------
    @Test
    public void invariantsHoldAfterAMixOfOperations() {
        limit(Side.SELL, "100.00", 5);
        limit(Side.SELL, "101.00", 5);
        SubmitResult bid = limit(Side.BUY, "99.00", 5);
        limit(Side.BUY, "100.50", 8);
        engine.cancel(bid.orderId());
        engine.submit(OrderRequest.market(SYM, Side.SELL, 2));

        engine.verifyInvariants(); // would throw if the book were inconsistent
    }

    @Test
    public void concurrentSubmissionsKeepTheBookConsistent() throws Exception {
        int threads = 4;
        int perThread = 5000;
        MatchingEngine eng = new MatchingEngine();
        LongAdder volume = new LongAdder();
        ConcurrentHashMap<Long, LongAdder> filledByOrder = new ConcurrentHashMap<>();
        eng.addTradeListener(t -> {
            volume.add(t.quantity());
            filledByOrder.computeIfAbsent(t.buyOrderId(), k -> new LongAdder()).add(t.quantity());
            filledByOrder.computeIfAbsent(t.sellOrderId(), k -> new LongAdder()).add(t.quantity());
        });

        ConcurrentHashMap<Long, Long> quantities = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            long seed = t;
            Callable<Object> task = () -> {
                Random rnd = new Random(seed);
                start.await();
                for (int i = 0; i < perThread; i++) {
                    Side side = rnd.nextBoolean() ? Side.BUY : Side.SELL;
                    long price = 9_900 + rnd.nextInt(200);
                    long qty = 1 + rnd.nextInt(50);
                    SubmitResult r = eng.submit(OrderRequest.limit(SYM, side, price, qty));
                    quantities.put(r.orderId(), qty);
                }
                return null;
            };
            futures.add(pool.submit(task));
        }
        start.countDown();
        for (Future<Object> f : futures) {
            f.get();
        }
        pool.shutdown();

        eng.verifyInvariants();
        assertTrue("some trades must have happened", volume.sum() > 0);

        // no order was ever filled for more than its quantity
        for (var entry : filledByOrder.entrySet()) {
            long quantity = quantities.get(entry.getKey());
            assertTrue("order " + entry.getKey() + " over-filled", entry.getValue().sum() <= quantity);
        }
        // conservation: submitted quantity = 2 x traded volume (each trade fills a buy and a sell) + still resting
        long submitted = quantities.values().stream().mapToLong(Long::longValue).sum();
        BookSnapshot snap = eng.snapshot(SYM, Integer.MAX_VALUE);
        long resting = snap.bids().stream().mapToLong(BookSnapshot.Level::quantity).sum()
                + snap.asks().stream().mapToLong(BookSnapshot.Level::quantity).sum();
        assertEquals(submitted - 2 * volume.sum(), resting);
    }
}

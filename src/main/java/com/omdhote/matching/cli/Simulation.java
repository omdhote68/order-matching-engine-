package com.omdhote.matching.cli;

import com.omdhote.matching.MatchingEngine;
import com.omdhote.matching.OrderRequest;
import com.omdhote.matching.OrderStatus;
import com.omdhote.matching.Side;
import com.omdhote.matching.SubmitResult;
import com.omdhote.matching.TimeInForce;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.LongAdder;

/**
 * Load test: fires a random mix of orders at the engine, then checks that every order book is still consistent.
 *
 * <pre>
 *   java -cp out com.omdhote.matching.cli.Simulation [operations] [threads] [symbols] [seed]
 *   java -cp out com.omdhote.matching.cli.Simulation 200000 4 3 42
 * </pre>
 * The numbers depend on your machine; run it yourself and quote your own results.
 */
public final class Simulation {

    public record Config(int operations, int threads, int symbols, long seed) {
    }

    public record Report(long submitted, long cancelsTried, long cancelsDone, long trades, long volume,
                         double seconds, long p50Nanos, long p99Nanos, long maxNanos,
                         boolean invariantsOk, String invariantMessage) {
        public double ordersPerSecond() {
            return seconds == 0 ? 0 : submitted / seconds;
        }
    }

    private Simulation() {
    }

    public static Report run(Config cfg) throws InterruptedException {
        MatchingEngine engine = new MatchingEngine();
        LongAdder trades = new LongAdder();
        LongAdder volume = new LongAdder();
        LongAdder submitted = new LongAdder();
        LongAdder cancelsTried = new LongAdder();
        LongAdder cancelsDone = new LongAdder();
        engine.addTradeListener(t -> {
            trades.increment();
            volume.add(t.quantity());
        });

        String[] symbols = new String[cfg.symbols()];
        for (int i = 0; i < symbols.length; i++) {
            symbols[i] = "SYM" + (i + 1);
        }

        int threads = cfg.threads();
        long[][] latencies = new long[threads][];
        Thread[] workers = new Thread[threads];
        CountDownLatch start = new CountDownLatch(1);
        for (int w = 0; w < threads; w++) {
            int index = w;
            int ops = cfg.operations() / threads + (w == 0 ? cfg.operations() % threads : 0);
            latencies[w] = new long[ops];
            workers[w] = new Thread(() -> {
                Random rnd = new Random(cfg.seed() + index);
                double[] mid = new double[symbols.length];
                Arrays.fill(mid, 10_000); // 100.00 in cents
                ArrayList<Long> open = new ArrayList<>();
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                int recorded = 0;
                for (int i = 0; i < ops; i++) {
                    int s = rnd.nextInt(symbols.length);
                    mid[s] = Math.max(500, mid[s] + rnd.nextGaussian() * 2);
                    long m = Math.round(mid[s]);
                    int roll = rnd.nextInt(100);

                    if (roll >= 96 && !open.isEmpty()) { // 4%: cancel one of our resting orders
                        int pick = rnd.nextInt(open.size());
                        long id = open.get(pick);
                        open.set(pick, open.get(open.size() - 1));
                        open.remove(open.size() - 1);
                        cancelsTried.increment();
                        if (engine.cancel(id)) {
                            cancelsDone.increment();
                        }
                        continue;
                    }

                    Side side = rnd.nextBoolean() ? Side.BUY : Side.SELL;
                    long qty = 1 + rnd.nextInt(100);
                    long away = 1 + rnd.nextInt(50);
                    OrderRequest request;
                    if (roll < 55) {            // passive limit: waits on the book
                        request = OrderRequest.limit(symbols[s], side, side == Side.BUY ? m - away : m + away, qty);
                    } else if (roll < 80) {     // aggressive limit: crosses the spread
                        request = OrderRequest.limit(symbols[s], side, side == Side.BUY ? m + away : m - away, qty);
                    } else if (roll < 88) {     // market
                        request = OrderRequest.market(symbols[s], side, qty);
                    } else if (roll < 93) {     // IOC near the mid price
                        request = OrderRequest.limit(symbols[s], side, m + rnd.nextInt(21) - 10, qty,
                                TimeInForce.IOC);
                    } else {                    // FOK, small and aggressive
                        request = OrderRequest.limit(symbols[s], side, side == Side.BUY ? m + away : m - away,
                                1 + rnd.nextInt(20), TimeInForce.FOK);
                    }

                    long t0 = System.nanoTime();
                    SubmitResult result = engine.submit(request);
                    latencies[index][recorded++] = System.nanoTime() - t0;
                    submitted.increment();
                    if (result.status() == OrderStatus.NEW || result.status() == OrderStatus.PARTIALLY_FILLED) {
                        open.add(result.orderId());
                    }
                }
                latencies[index] = Arrays.copyOf(latencies[index], recorded);
            }, "sim-worker-" + w);
            workers[w].start();
        }

        long begin = System.nanoTime();
        start.countDown();
        for (Thread worker : workers) {
            worker.join();
        }
        double seconds = (System.nanoTime() - begin) / 1e9;

        long[] all = Arrays.stream(latencies).flatMapToLong(Arrays::stream).sorted().toArray();
        boolean ok = true;
        String message = "";
        try {
            engine.verifyInvariants();
        } catch (IllegalStateException e) {
            ok = false;
            message = e.getMessage();
        }
        return new Report(submitted.sum(), cancelsTried.sum(), cancelsDone.sum(), trades.sum(), volume.sum(),
                seconds, percentile(all, 0.50), percentile(all, 0.99), all.length == 0 ? 0 : all[all.length - 1],
                ok, message);
    }

    private static long percentile(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0;
        }
        return sorted[Math.min(sorted.length - 1, (int) (sorted.length * p))];
    }

    public static void main(String[] args) throws InterruptedException {
        Config cfg = new Config(intArg(args, 0, 200_000), intArg(args, 1, 1), intArg(args, 2, 3),
                intArg(args, 3, 42));
        System.out.printf("Simulating %,d operations, %d thread(s), %d symbol(s), seed %d ...%n",
                cfg.operations(), cfg.threads(), cfg.symbols(), cfg.seed());
        Report r = run(cfg);
        System.out.printf("Orders submitted : %,d%n", r.submitted());
        System.out.printf("Cancels          : %,d done of %,d tried%n", r.cancelsDone(), r.cancelsTried());
        System.out.printf("Trades           : %,d (volume %,d)%n", r.trades(), r.volume());
        System.out.printf("Elapsed          : %.2f s  ->  %,.0f orders/s%n", r.seconds(), r.ordersPerSecond());
        System.out.printf("Latency per order: p50 %,d ns, p99 %,d ns, max %,d ns%n",
                r.p50Nanos(), r.p99Nanos(), r.maxNanos());
        System.out.println("Book invariants  : " + (r.invariantsOk() ? "OK" : "FAILED - " + r.invariantMessage()));
        if (!r.invariantsOk()) {
            System.exit(1);
        }
    }

    private static int intArg(String[] args, int index, int fallback) {
        if (args.length <= index) {
            return fallback;
        }
        int value = Integer.parseInt(args[index]);
        if (value <= 0) {
            throw new IllegalArgumentException("arguments must be positive");
        }
        return value;
    }
}

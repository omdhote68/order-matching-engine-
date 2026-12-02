# Order Matching Engine (Java)

A price-time priority matching engine written in plain Java 17 (no frameworks). It keeps a limit order book per symbol, matches incoming orders against it, reports trades, and ships with a command-line client and a multi-threaded load simulation.

## Features

- **Order types:** LIMIT and MARKET
- **Time in force:** GTC (rest on book), IOC (fill what you can, cancel the rest), FOK (fill completely or not at all)
- **Price-time priority:** best price first; at the same price, earliest order first
- **Trades execute at the resting (maker) order's price**
- **Cancel** by order id in O(1) lookup
- **Depth snapshots** (aggregated levels, best bid/ask, spread)
- **Trade listeners** for downstream reporting
- **Integer prices** (cents as `long`) - no floating-point rounding bugs
- **Invariant checker** that verifies book consistency (used by tests and the simulation)

## Design

| Piece | Choice | Why |
|---|---|---|
| Book sides | `TreeMap<Long, PriceLevel>` (bids in reverse order) | Best price is always the first key; O(log P) per level |
| Price level | `LinkedHashMap<Long, Order>` | Keeps arrival order (time priority) and gives O(1) removal on cancel |
| Order index | `HashMap<Long, Order>` per book | O(1) cancel lookup |
| Concurrency | One `synchronized` lock per symbol book | Different symbols match in parallel; one symbol is strictly sequential, which matching requires |
| Money | `long` cents | Exact arithmetic |
| FOK | Liquidity pre-check before touching the book | A killed FOK leaves the book unchanged |

Trade listeners are called while the book lock is held, so trades are delivered in exact execution order. Listeners should therefore be fast. A listener that throws is logged and does not break matching.

## Build and run

Requires JDK 17+.

**With Maven**
```
mvn test
mvn package
java -cp target/classes com.omdhote.matching.cli.Main --demo
```

**Local HTTP API**
```
mvn exec:java -Dexec.mainClass=com.omdhote.matching.api.ApiMain
```
The API and browser interface bind only to `127.0.0.1`. With no port argument it asks the operating system for a free port and prints its URL; open that URL to use the Matchline order-entry and market-depth UI. You can also pass a fixed port (for example `mvn exec:java -Dexec.mainClass=com.omdhote.matching.api.ApiMain -Dexec.args=8080`).

## Web interface

The Matchline UI is a single `index.html` file at `src/main/resources/static/index.html`, served by the Java HTTP server at its root URL.

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/health` | Health check |
| `GET` | `/symbols` | List symbols with books |
| `POST` | `/orders` | Submit an order |
| `DELETE` | `/orders/{id}` | Cancel a resting order |
| `GET` | `/books/{symbol}?depth=5` | Read aggregated book levels |
| `GET` | `/trades?limit=100` | Read recent trades |

Submit an order with JSON such as `{"symbol":"AAPL","side":"SELL","type":"LIMIT","quantity":100,"price":"150.25","timeInForce":"GTC"}`. Prices are decimal strings with at most two fractional digits. `timeInForce` defaults to `GTC` for limit orders and `IOC` for market orders. The API retains the latest 10,000 trades in memory.

**With plain javac**
```
mkdir out
javac --release 17 -d out $(find src/main -name "*.java")
java -cp out com.omdhote.matching.cli.Main --demo    # scripted walk-through
java -cp out com.omdhote.matching.cli.Main           # interactive
```

## CLI commands

| Command | Meaning |
|---|---|
| `BUY <symbol> <qty> <price> [GTC\|IOC\|FOK]` | Limit buy |
| `SELL <symbol> <qty> <price> [GTC\|IOC\|FOK]` | Limit sell |
| `MARKET <BUY\|SELL> <symbol> <qty> [IOC\|FOK]` | Market order |
| `CANCEL <orderId>` | Cancel a resting order |
| `BOOK <symbol> [depth]` | Show the order book |
| `TRADES [n]` | Show the last n trades |
| `HELP`, `QUIT` | |

Example:
```
> SELL AAPL 100 150.25
Order 1 NEW (resting 100)
> BUY AAPL 60 150.25
TRADE #1 AAPL 60 @ 150.25  (buy order 2, sell order 1)
Order 2 FILLED
```

## Load simulation

```
java -cp out com.omdhote.matching.cli.Simulation [operations] [threads] [symbols] [seed]
```

Generates a random mix (passive limits, aggressive limits, market, IOC, FOK, cancels), measures per-order latency, and verifies book invariants at the end.

Sample run in a small cloud sandbox (200,000 operations, 4 threads, 3 symbols, seed 42): about 700k orders/s, p50 ~0.5 microseconds, invariants OK. These numbers depend entirely on your machine; run it yourself before quoting any figure.

## Tests

43 JUnit 4 tests cover: resting, exact and partial fills, maker-price execution, price and time priority, multi-level sweeps, market/IOC/FOK behaviour, cancels, validation, separate and case-insensitive symbols, depth snapshots, listener ordering, a failing listener, the CLI and HTTP API, price parsing, and a concurrent test (4 threads x 5,000 orders) checking invariants and quantity conservation.

## Limitations (deliberate scope)

- No self-trade prevention, order amendment, stop orders or iceberg orders
- In memory only - no persistence or recovery
- No external exchange connectivity; the HTTP API binds to localhost only
- Two-decimal prices only

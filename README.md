# Market data cache

A Spring Boot service that caches prices for traded instruments from several vendors and passes them on to
downstream systems. Vendors publish prices over REST or WebSocket. Clients read the latest prices over REST, either
all prices from one vendor or one instrument's prices from each vendor, or subscribe over WebSocket to receive
changes as they happen. Prices more than 30 days old are removed.

Usage comes first, then the [design](#design): sequence diagrams, the domain model, the patterns used, and the
problems met along the way.

- [Quick start](#quick-start)
- [Build and test](#build-and-test)
- [Usage reference](#usage-reference)
  - [Authentication](#authentication)
  - [Prices](#prices)
  - [REST endpoints](#rest-endpoints)
  - [Publishing over WebSocket](#publishing-over-websocket)
  - [Subscribing over WebSocket](#subscribing-over-websocket)
- [Configuration](#configuration)
- [Design](#design)
  - [Architecture](#architecture)
  - [Sequence diagrams](#sequence-diagrams)
  - [Domain model](#domain-model)
  - [Design patterns](#design-patterns)
  - [Changing the persistence](#changing-the-persistence)
  - [Testing](#testing)
  - [Problems encountered](#problems-encountered)
  - [Known limitations](#known-limitations)

## Quick start

You need JDK 25 or later. Maven is not needed, as the bundled wrapper `./mvnw` downloads it. Node.js is only needed
for the optional `wscat` step.

**1. Start the server**, setting a password for each of the two vendors it knows, `bloomberg` and `internal`:

```bash
BLOOMBERG_PASSWORD=secret INTERNAL_PASSWORD=secret ./mvnw spring-boot:run
```

It listens on http://localhost:8080. Prices are saved in `data/prices/`, so any from an earlier run are loaded again.

**2. Publish a price** as `bloomberg`, then read it back:

```bash
curl -u bloomberg:secret -X POST localhost:8080/api/market-data -H 'Content-Type: application/json' \
  -d "{\"symbol\": \"AAPL\", \"bid\": 189.98, \"ask\": 190.02, \"last\": 190.00, \"timestamp\": \"$(date -u +%FT%TZ)\"}"

curl localhost:8080/api/market-data/AAPL
```

**3. Feed it a stream of prices.** `demo/PriceFeeder.java` publishes a random walk of prices over WebSocket and needs
only a JDK. Run one copy for each vendor in separate terminals:

```bash
PUBLISHER_PASSWORD=secret java demo/PriceFeeder.java --user=bloomberg
PUBLISHER_PASSWORD=secret java demo/PriceFeeder.java --user=internal
```

`--user` is the vendor to log in as, and `PUBLISHER_PASSWORD` (or `--password`) is the password it sends. That must
match the vendor's password on the server, `BLOOMBERG_PASSWORD` or `INTERNAL_PASSWORD` in step 1.

Other options: `--url` (default `ws://localhost:8080/ws/publish`), `--symbols=AAPL,MSFT` (default
`AAPL,MSFT,GOOGL,EURUSD,BTCUSD`), `--interval` in ms (default 1000) and `--count` rounds (default 0, meaning until
Ctrl+C).

**4. Watch prices change.** See both vendors' prices for one symbol:

```bash
curl localhost:8080/api/market-data/AAPL/vendors
```

Or subscribe with [wscat](https://github.com/websockets/wscat), a command-line WebSocket client that `npx` runs
without installing it:

```bash
npx wscat -c ws://localhost:8080/ws/subscribe
```

At the `>` prompt, type a request and press Enter. Current prices arrive straight away, then each change:

```text
> {"action": "subscribe", "symbols": ["AAPL", "MSFT"]}
< {"symbol":"AAPL","vendor":"bloomberg","bid":189.70,"ask":189.74,"last":189.72,"timestamp":"...","receivedAt":"..."}
> {"action": "subscribe", "vendors": ["internal"]}
> {"action": "unsubscribe", "symbols": ["MSFT"]}
```

wscat can also publish by hand:

```bash
npx wscat -c ws://localhost:8080/ws/publish --auth bloomberg:secret
> {"symbol": "AAPL", "bid": 189.98, "ask": 190.02, "last": 190.00, "timestamp": "2026-12-11T10:15:30Z"}
```

Set `timestamp` to the current UTC time: a price older than the cached one is ignored, and one in the future
causes newer real prices to be ignored until that time. Accepted prices get no reply, so watch for them in the
subscriber's window.

## Build and test

```bash
./mvnw test             # run the tests
./mvnw spring-boot:run  # run the server on http://localhost:8080
./mvnw package          # build target/takehome-1.0.0-SNAPSHOT.jar, running the tests first
java -jar target/takehome-1.0.0-SNAPSHOT.jar
```

## Usage reference

### Authentication

Reading and subscribing need no credentials. Publishing, over REST or WebSocket, needs HTTP Basic credentials for a
user with the `PUBLISHER` role. **The username is the vendor**: prices are recorded as coming from whoever
published them. The vendors are set in `application.yaml`:

| Username (vendor) | Role        | Password variable    |
|-------------------|-------------|----------------------|
| `bloomberg`       | `PUBLISHER` | `BLOOMBERG_PASSWORD` |
| `internal`        | `PUBLISHER` | `INTERNAL_PASSWORD`  |

If a password is not set, a random one is generated and logged at startup. To add a vendor, see
[Configuration](#configuration).

Missing or wrong credentials get a 401. A user without the `PUBLISHER` role gets a 403 when publishing. Basic
credentials are not encrypted, so use TLS (`https`/`wss`) anywhere other than localhost.

### Prices

A vendor publishes a price as:

```json
{"symbol": "AAPL", "bid": 189.98, "ask": 190.02, "last": 190.00, "timestamp": "2026-12-09T10:15:30Z"}
```

All fields are required. `timestamp` is when the vendor priced it, in ISO-8601 UTC. The cache adds the vendor and
the time it received the price, and returns prices as:

```json
{"symbol": "AAPL", "vendor": "bloomberg", "bid": 189.98, "ask": 190.02, "last": 190.00,
 "timestamp": "2026-12-09T10:15:30Z", "receivedAt": "2026-12-09T10:15:30.120Z"}
```

The rules:

- **One price per vendor per symbol.** Only the latest price from each vendor is kept for each symbol.
- **Newest wins.** A price with an older `timestamp` than the one cached from that vendor is ignored. The *latest
  price for a symbol* is the one with the newest `timestamp` from any vendor. If two vendors' timestamps are equal,
  the one received last wins.
- **Prices expire after 30 days.** A price whose `timestamp` is more than 30 days old is removed and treated as if
  it never existed: looking it up gives a 404, and lists and subscriptions leave it out. Publishing a price that is
  already more than 30 days old is rejected, with a 400 over REST or an error reply over WebSocket.
- **Symbols are case-insensitive, vendors are not.** `aapl` and `AAPL` are the same symbol, and symbols are returned
  in upper case.

### REST endpoints

| Request                                       | Returns                                                                                                                        |
|-----------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------|
| `GET /api/market-data`                        | The latest price for every symbol, from any vendor                                                                             |
| `GET /api/market-data?vendor={vendor}`        | **All prices from one vendor:** its latest price for each symbol it has published                                              |
| `GET /api/market-data/{symbol}`               | The latest price for one symbol from any vendor, or 404                                                                        |
| `GET /api/market-data/{symbol}/vendors`       | **One instrument from each vendor:** the latest price from each vendor, or 404 if the symbol has no prices. Add `?vendor=a,b` for only those vendors, leaving out any without a price |
| `GET /api/market-data/{symbol}/vendors/{vendor}` | One vendor's latest price for one symbol, or 404                                                                            |
| `POST /api/market-data`                       | Publishes a price (needs a publisher login)                                                                                    |
| `GET /actuator/health`, `GET /actuator/info`  | Health check and app info                                                                                                      |

Publishing:

```bash
curl -u bloomberg:<password> -X POST localhost:8080/api/market-data -H 'Content-Type: application/json' \
  -d '{"symbol": "AAPL", "bid": 189.98, "ask": 190.02, "last": 190.00, "timestamp": "2026-12-09T10:15:30Z"}'
```

This returns 200 with the latest price now cached for the symbol, without `vendor` or `receivedAt`. That is the
price just sent unless another price was newer, in which case it is the newer one, which may be from another vendor.
An invalid price gets a 400 with a body such as `{"error": "symbol is required"}`.

### Publishing over WebSocket

Connect to `ws://localhost:8080/ws/publish` with an `Authorization: Basic` header on the handshake, and send one
price per text message, in the format above. Accepted prices are not acknowledged. An invalid message gets a reply
such as `{"error": "symbol is required"}`, and the connection stays open.

### Subscribing over WebSocket

Connect to `ws://localhost:8080/ws/subscribe`; no credentials are needed. Send requests as text messages, one per
message, choosing symbols, vendors or both. They can be changed at any time:

```json
{"action": "subscribe", "symbols": ["AAPL", "MSFT"]}
{"action": "unsubscribe", "symbols": ["MSFT"]}
{"action": "subscribe", "vendors": ["bloomberg"]}
{"action": "subscribe", "symbols": ["AAPL", "MSFT"], "vendors": ["bloomberg"]}
```

| Request contains     | Receives                                             |
|----------------------|------------------------------------------------------|
| `symbols` only       | The latest price of each symbol, from any vendor     |
| `vendors` only       | Every symbol from each vendor                        |
| `symbols` and `vendors` | Each of the symbols from each of the vendors      |

- **Current prices first, then changes.** On subscribing, the current prices are sent straight away, in the same
  format as REST, then each change. A symbol with no price yet, or only an expired one, is sent once it has a price.
- **Each symbol, vendor, or symbol and vendor pair is a separate subscription**, so unsubscribe with the same
  combination that was subscribed to. One connection can have at most 100. A price that matches several of them is
  sent once.
- **Invalid requests** get a reply such as `{"error": "symbols or vendors is required"}`, and the connection stays
  open.

## Configuration

Settings are in `src/main/resources/application.yaml`. Any of them can be overridden on the command line, for
example `java -jar target/takehome-1.0.0-SNAPSHOT.jar --server.port=9090`.

| Setting                            | Default         | Meaning                                                                                                     |
|------------------------------------|-----------------|-------------------------------------------------------------------------------------------------------------|
| `server.port`                      | `8080`          | HTTP and WebSocket port                                                                                     |
| `marketdata.security.users.<name>` | `bloomberg`, `internal` | Users who can log in, each with a `password` and `roles`. A password can be plain text or encoded with a prefix such as `{bcrypt}`; if blank, one is generated |
| `marketdata.priceSnapshotDir`      | `./data/prices` | **Required.** Where the latest prices are saved, one `<SYMBOL>.jsonl` file per symbol, to be loaded again at startup |
| `marketdata.priceJournalDir`       | not set         | Optional. If set, every published price is also appended to a `<SYMBOL>.jsonl` audit journal here, including prices the cache ignored for being older |

To add a vendor, add a user with the `PUBLISHER` role:

```yaml
marketdata:
  security:
    users:
      reuters:
        password: ${REUTERS_PASSWORD:}
        roles: PUBLISHER
```

## Design

### Architecture

```mermaid
flowchart LR
    subgraph connectors["Connectors (com.marketdata.connectors)"]
        REST[MarketDataController]
        WSP[WSPricePublishHandler]
        WSS[WSPriceSubscribeHandler / PriceSubscriber]
    end
    subgraph core["Cache (com.marketdata)"]
        SVC[MarketDataService]
    end
    subgraph store["Storage (com.marketdata.store)"]
        REPO[[PriceRepository]]
        MEM[InMemoryPriceRepository]
    end
    subgraph prices["Distribution (com.marketdata.prices)"]
        REG[SubscriptionRegistry]
        SUB[PriceSubscription<br/>queue + thread each]
    end
    subgraph listeners["Listeners (com.marketdata.listeners)"]
        SNAP[PriceSnapshotStore]
        JOUR[PriceJournal - optional]
    end

    Vendors -->|publish| REST & WSP
    REST -->|MarketDataService| SVC
    WSP -->|PricePublisher| SVC
    Clients -->|read| REST
    Clients <-->|subscribe| WSS
    WSS -->|PriceSource| SVC
    WSS -->|topics| REG
    SVC --> REPO
    MEM -.implements.-> REPO
    SVC -->|dispatch| REG --> SUB
    SUB --> WSS & SNAP & JOUR
```

- **Connectors** translate between the outside world and the cache. The WebSocket handlers use two interfaces,
  `PricePublisher` (inbound, used to publish) and `PriceSource` (outbound, used to read), and the subscriber also
  uses the `SubscriptionRegistry` to choose its topics. `MarketDataController` takes `MarketDataService` directly,
  as it both publishes and reads.
- **`MarketDataService`** implements both. It owns the rules: newest wins, the latest price per symbol, and 30-day
  expiry. It stores prices through a `PriceRepository`, and tells the `SubscriptionRegistry` about each one published.
- **`PriceRepository`** is the only place prices are kept. `InMemoryPriceRepository` holds a map of symbol to a map
  of vendor to price.
- **`SubscriptionRegistry`** maps each `Topic` (all prices, a symbol, a vendor, or a vendor and symbol pair) to the
  subscriptions that want it. Each `PriceSubscription` has its own bounded queue and virtual thread, so publishing
  never waits for a listener.
- **Listeners** are anything that subscribes: WebSocket clients, the snapshot store that saves prices across
  restarts, and the optional journal.

Two read paths are offered because they serve different clients. REST suits one-off queries and the two lookups the
requirements ask for (all prices from a vendor, and one instrument from each vendor). WebSocket subscriptions suit
downstream systems that need every change without polling.

### Sequence diagrams

#### Publishing a price

The same for REST and WebSocket. Only the connector differs.

```mermaid
sequenceDiagram
    autonumber
    actor Vendor
    participant Sec as Spring Security
    participant Conn as Controller / WSPricePublishHandler
    participant Svc as MarketDataService
    participant Repo as PriceRepository
    participant Reg as SubscriptionRegistry
    participant Sub as PriceSubscription (per listener)
    participant L as Listener (PriceSubscriber, PriceSnapshotStore, PriceJournal)

    Vendor->>Sec: POST price / WS message (Basic auth on handshake)
    Sec->>Sec: check PUBLISHER role (else 401/403)
    Sec->>Conn: request, principal = vendor
    Conn->>Conn: parse and validate MarketData (else 400 / error reply)
    Conn->>Svc: publish(PublishedMarketData(price, vendor, receivedAt))
    activate Svc
    Note over Svc,Repo: put() is synchronized
    Svc->>Repo: saveIfNewer(price)
    Repo-->>Svc: price stored for this vendor (kept if newer)
    Svc->>Repo: findBySymbol(symbol)
    Repo-->>Svc: one price per vendor
    Svc->>Svc: latest = newest of those
    Svc->>Reg: dispatch(PriceEvent(price, current = latest is price))
    Reg->>Reg: topics = all, symbol, vendor, vendor+symbol
    loop each subscription to any of those topics, once each
        Reg->>Sub: offer(event), never blocks
        alt queue full
            Sub-->>Sub: drop it, count it, call onOverflow once
        end
    end
    Svc-->>Conn: latest price for the symbol
    deactivate Svc
    Conn-->>Vendor: 200 with latest (REST) / nothing (WS)
    Sub->>L: onPrice(event), on the subscription's own thread
```

#### Subscribing over WebSocket

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant H as WSPriceSubscribeHandler
    participant PS as PriceSubscriber
    participant Reg as SubscriptionRegistry
    participant Sub as PriceSubscription
    participant Src as PriceSource (MarketDataService)

    Client->>H: connect /ws/subscribe
    H->>PS: new PriceSubscriber(session)
    PS->>Reg: subscribe(onPrice, capacity 1,000, onOverflow = disconnect)
    Reg->>Sub: create and start virtual thread
    Client->>H: subscribe request for symbol AAPL
    H->>H: parse SubscriptionRequest into topics (else error reply)
    H->>PS: subscribe(topics)
    PS->>PS: check at most 100 subscriptions (else error reply)
    PS->>Reg: add(topic, subscription), before reading prices so no change is missed
    PS->>Src: get(AAPL), the current price
    Src-->>PS: price, unless none or expired
    PS->>PS: record as last sent for the topic
    PS-->>Client: current price

    Note over Reg,Sub: later, a price is published and dispatched
    Reg->>Sub: offer(event)
    Sub->>PS: onPrice(event)
    PS->>Src: get the latest for each matching topic
    PS->>PS: skip any already sent
    PS-->>Client: changed prices, oldest first

    alt more than 1,000 events waiting
        Sub->>PS: onOverflow
        PS->>Reg: remove(every topic)
        PS->>Sub: close()
        PS-->>Client: close connection (SESSION_NOT_RELIABLE)
    end
```

`PriceSubscriber` treats an event only as a sign that something changed. It sends the latest price from the cache,
not the one in the event, so a client that falls behind skips straight to the latest price.

#### Startup and saving prices

```mermaid
sequenceDiagram
    autonumber
    participant Spring
    participant Snap as PriceSnapshotStore
    participant Reg as SubscriptionRegistry
    participant Svc as MarketDataService
    participant Disk as data/prices/*.jsonl

    Spring->>Snap: create (fails if priceSnapshotDir is not set)
    Snap->>Reg: subscribe and add(ALL_PRICES)
    Spring->>Snap: run() once the context has started
    Snap->>Disk: list and read each file whole
    alt file can't be read
        Snap->>Snap: log and skip that file
    else
        Snap->>Svc: put(price) for each, which does not notify subscribers
    end

    Note over Snap,Svc: later, for each published price
    Reg->>Snap: onPrice(event)
    Snap->>Svc: getAllForSymbol(symbol)
    Snap->>Disk: write temp file, fsync, atomic rename over SYMBOL.jsonl
```

#### Reading and expiry

Reads have no diagram, as they are a lookup. The connector calls a `PriceSource` method, and the service reads from
the repository and leaves out any price more than 30 days old. Expired prices are not removed by a scheduled job.
Instead, a lookup that finds one deletes it there and then, through `deleteIfOlderThan`, which checks again so that a
newer price saved in the meantime is kept. As only the latest price from each vendor for each symbol is stored, prices
that are never looked up can't build up without limit.

### Domain model

The persisted object is a `PublishedMarketData`, with its `MarketData`. The repository stores one of these for each
symbol and vendor pair.

```mermaid
classDiagram
    direction LR
    class MarketData {
        <<record>>
        String symbol
        BigDecimal bid
        BigDecimal ask
        BigDecimal last
        Instant timestamp
    }
    class PublishedMarketData {
        <<record>>
        MarketData marketData
        String vendor
        Instant receivedAt
    }
    class PriceEvent {
        <<record>>
        PublishedMarketData price
        boolean current
    }
    class Topic {
        <<sealed interface>>
        of(PublishedMarketData) Set~Topic~
    }
    class AllPrices {
        <<record>>
    }
    class ForSymbol {
        <<record>>
        String symbol
    }
    class ForVendor {
        <<record>>
        String vendor
    }
    class ForSourceAndSymbol {
        <<record>>
        String vendor
        String symbol
    }
    class PriceRepository {
        <<interface>>
        saveIfNewer(PublishedMarketData) PublishedMarketData
        find(symbol, vendor) Optional
        findBySymbol(symbol) Collection
        findByVendor(vendor) Collection
        findAll() Collection
        deleteIfOlderThan(symbol, vendor, cutoff)
    }
    class InMemoryPriceRepository

    PublishedMarketData *-- MarketData
    PriceEvent --> PublishedMarketData
    Topic <|.. AllPrices
    Topic <|.. ForSymbol
    Topic <|.. ForVendor
    Topic <|.. ForSourceAndSymbol
    PriceRepository <|.. InMemoryPriceRepository
    PriceRepository "1" o-- "*" PublishedMarketData : one per symbol and vendor
```

- `MarketData.symbol` is normalised to upper case, and `timestamp` is when the vendor priced it.
- `PublishedMarketData.vendor` is the publisher's username, and `receivedAt` is when the cache received it.
- `PriceEvent.current` says whether the price is now the latest for its symbol.

`PriceEvent` and `Topic` are not persisted. They describe what is sent to whom. Clients see a flattened
`PriceMessage`, so the wire format doesn't change if the domain records do.

### Design patterns

- **Repository.** `PriceRepository` hides how prices are stored, behind operations that any store can do
  atomically. The service holds the business rules, and the repository only stores.
- **Ports and adapters.** `PricePublisher` and `PriceSource` are the inbound and outbound ports, and the WebSocket
  handlers are adapters that use only those (plus the `SubscriptionRegistry` for subscribers). The REST controller
  uses `MarketDataService` directly rather than the two ports. Either way, a new way to publish or read, such as FIX
  or Kafka, is a new class in `connectors` that needs no change to the cache.
- **Publish/subscribe, with topics.** `SubscriptionRegistry` sends each price to the subscribers of its topics. The
  cache doesn't know who is listening, so the snapshot store, the journal and WebSocket clients are all just
  subscribers.
- **Producer/consumer with a bounded queue.** Each `PriceSubscription` has a queue and a virtual thread of its own.
  Publishers only ever `offer`, which never blocks, so one slow listener can't hold up publishing or other listeners.
- **Immutable value objects.** The domain types are records, validated in their constructors, so they can be shared
  between threads safely.
- **Sealed types.** `Topic` is a sealed interface, so `switch` statements over it are checked by the compiler to
  cover every kind.
- **Dependency injection.** Spring wires the pieces together through constructors, which is what lets tests build
  them with fakes or a fixed clock.

### Changing the persistence

Prices are kept in memory by `InMemoryPriceRepository`, as the requirements allow. To use a database instead,
implement `PriceRepository` and make it the Spring bean in place of the in-memory one. Nothing else changes. For
example, with SQL:

| Method              | SQL                                                                                                       |
|---------------------|-----------------------------------------------------------------------------------------------------------|
| table               | `price(symbol, vendor, bid, ask, last, timestamp, received_at, PRIMARY KEY (symbol, vendor))`            |
| `saveIfNewer`       | `INSERT … ON CONFLICT (symbol, vendor) DO UPDATE … WHERE price.timestamp <= excluded.timestamp`, then select the row |
| `findBySymbol` etc. | `SELECT … WHERE symbol = ?` / `vendor = ?`                                                                |
| `deleteIfOlderThan` | `DELETE FROM price WHERE symbol = ? AND vendor = ? AND timestamp < ?`                                    |

Each operation is a single atomic statement, which is why the interface is shaped this way. The service's lock
around saving and working out the latest price is enough for one instance. With several instances, see
[Known limitations](#known-limitations).

The snapshot store is not part of this. It exists only because the in-memory repository forgets everything on
restart, and with a database it could be turned off.

### Testing

Each class has unit tests next to it under `src/test/java`, using real collaborators where they are cheap, such as
the in-memory repository and the registry, and a fixed `Clock` for expiry:

| Area                           | Tests                                                                                           |
|--------------------------------|-------------------------------------------------------------------------------------------------|
| Storage                        | `InMemoryPriceRepositoryTest`: newest wins per vendor, conditional delete                       |
| Cache rules                    | `MarketDataServiceTest`: latest per symbol, ties, every lookup, expiry                          |
| Distribution                   | `PriceSubscriptionTest`: ordering, topics, slow listeners, overflow, closing (covers `SubscriptionRegistry`) |
| Domain                         | `MarketDataTest`: validation and symbol normalisation                                           |
| Connectors                     | `MarketDataControllerTest`, `WSPricePublishHandlerTest`, `WSPriceSubscribeHandlerTest`, `PriceSubscriberTest`, `RolesTest` |
| Listeners                      | `PriceSnapshotStoreTest`, `PriceJournalTest`: files written, restart, bad files, enabling the journal |
| End to end                     | `PriceWebSocketIntegrationTest`, `AppTest`: the real server, security and WebSocket endpoints   |

Asynchronous behaviour is checked with Awaitility rather than sleeps. Configuration classes are covered by the Spring
tests that load them.

### Problems encountered

**Expiry prices.** Expired prices have very little cost and so the choice was made to expire prices when they are queried
for, rather than having some other mechanism for expiring them. This reduces any contention or scheduler that's needed
to do this job.

**Missing a change between subscribing and receiving current prices.** If the current prices were read first, a price
published just afterwards could be missed. The subscriber registers for the topic first, then sends current prices.
It remembers the last price sent for each topic, so a price that arrives both ways is only sent once.

**Prices lost on restart.** The assumption that this is going to have slow moving prices in means we need a way of
saving prices so that the service can be restarted. At present this is done via a price saver, though this would be
done in practice with an interface so that it could be done to a database in future. The choice to use a file for this
was simplicity.

### Known limitations

- **PriceSnapshotStore throughput** The onPrice method gets called for each price, this could result in a lot of writes to disk, it is on a different thread so it won't block the main thread, but if throughput becomes an issue a batch price listener could be created which will drain the queue and write once per drain, rather than writing for each of the prices. This is a real limitation.
- **A price timestamped in the future** blocks that vendor's newer real prices until that time. Rejecting prices
  more than a little ahead of the server's clock would fix this.
- **Basic auth** sends passwords with every request and needs TLS outside localhost. Passwords are plain text in
  configuration unless given with a prefix such as `{bcrypt}`.

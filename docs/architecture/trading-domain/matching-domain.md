# FlowTrade Matching Domain

**Status:** Domain Definition Complete  
**Initiative:** FT-03 — Trading Domain and Core Invariants  
**Owning Team:** Matching Team

---

## 1. Purpose and Scope

The Matching Engine is responsible for maintaining instrument-specific order books and determining executions between compatible orders.

It owns the authoritative matching decisions, order-book state, command sequencing and matching journal.

Its primary responsibilities are:

- Maintain order books for supported instruments.
- Enforce price-time priority.
- Match compatible buy and sell orders.
- Generate execution records.
- Process cancellations, expirations and instrument eligibility changes.
- Maintain deterministic and recoverable matching state.
- Publish committed matching outcomes to downstream services.

The Matching Engine must preserve correctness, deterministic behavior and financial integrity under concurrency, failures and recovery.

### Initial Scope

- Spot trading only.
- BUY and SELL orders.
- LIMIT orders only.
- GTC and GTD time-in-force.
- Continuous order-book matching.
- Single-instrument executions.
- Price-time priority.
- Self-trade prevention.

Advanced order types, derivatives, auctions and multi-leg trading are deferred.

---

## 2. Ownership and Service Boundaries

### 2.1 Matching Engine Ownership

The Matching Engine exclusively owns:

- Live order-book state.
- Matching decisions.
- Matching command sequencing.
- Matching outcomes.
- Order-book priority.
- Matching journal and recovery state.
- Matching command deduplication.
- Execution generation.
- Instrument eligibility enforcement at matching time.

### 2.2 Other Service Responsibilities

| Service | Responsibility |
|---|---|
| Order Service | Customer-facing order lifecycle and order records |
| Risk Service | Risk evaluation and reservation lifecycle |
| Execution Service | Durable execution and trade records |
| Portfolio Service | Balances, positions and financial ledger |
| Market Data Service | Market data ingestion and distribution |

Other services must not directly modify Matching Engine state.

Matching Engine must not directly modify another service's database.

---

## 3. Order Book and Matching Rules

### 3.1 Price-Time Priority

The Matching Engine enforces price-time priority.

For BUY orders:
- Higher prices have priority.
- At equal prices, earlier eligible orders have priority.

For SELL orders:
- Lower prices have priority.
- At equal prices, earlier eligible orders have priority.

Client-provided timestamps must never determine matching priority.

The authoritative matching sequence establishes the ordering of commands.

### 3.2 Matching Sequence and Order Priority

These are separate concepts.

**Matching sequence number:**
- Represents the authoritative position of a command in an instrument's event history.
- Monotonically increases per instrument.
- Is never reused.

**Priority sequence number:**
- Represents when an order entered the eligible order book.
- Determines time priority within a price level.
- Remains unchanged while the order rests in the book.

They may initially have the same value, but must be modeled separately.

Suspension and resumption must not reset an existing order's priority.

### 3.3 Execution Price

Executions occur at the resting order's price.

Examples:

- Resting SELL at ₹195, incoming BUY at ₹200: execution at ₹195.
- Resting BUY at ₹200, incoming SELL at ₹195: execution at ₹200.

### 3.4 Multiple Executions

One incoming order may match multiple resting orders.

Each match creates a separate execution with its own execution ID.

Matching continues until:

-
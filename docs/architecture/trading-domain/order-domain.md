# FlowTrade Order Domain

**Ticket:** FT-03-01  
**Owning Team:** Order Team  
**Status:** Domain decisions agreed  
**Scope:** Initial spot trading implementation

## 1. Purpose

This document defines the Order domain model, lifecycle, business rules and invariants for FlowTrade.

It establishes the domain-level contract for order creation, validation, risk approval, matching, execution, cancellation and expiry.

This document does not define database schemas, REST APIs, Kafka event schemas, implementation algorithms or infrastructure details. Those are addressed in subsequent design and implementation work.

## 2. Core Domain Concepts

### 2.1 Order

An Order represents a customer's intent to buy or sell an asset at a specified price and quantity.

Every order:

- Belongs to exactly one account.
- References exactly one instrument.
- Has an immutable original quantity.
- Has a side (BUY or SELL).
- Has an order type.
- Has a time-in-force policy.
- Has a lifecycle state.
- May have zero or more executions.

### 2.2 Instrument

An Instrument represents a tradable product or market.

For the initial implementation, FlowTrade supports spot trading pairs.

An instrument defines:

- Canonical `instrumentId`.
- Base asset.
- Quote asset.
- Price tick size.
- Quantity step size.
- Minimum quantity.
- Minimum notional value.
- Supported order types.
- Trading status.
- Instrument configuration version.

Orders reference the canonical `instrumentId`, not a display pair string.

Each accepted order captures the instrument configuration version applicable at acceptance. Existing orders must not be silently modified when instrument configuration changes.

Instrument configuration is centrally managed initially. A separate Instrument Service is not required for the first implementation.

## 3. Order Attributes

The following attributes define the logical Order domain model.

| Attribute | Description | Mutability |
|---|---|---|
| `orderId` | Globally unique order identifier | Immutable |
| `accountId` | Owning account | Immutable |
| `instrumentId` | Canonical instrument identifier | Immutable |
| `instrumentVersion` | Configuration version used for acceptance | Immutable |
| `side` | BUY or SELL | Immutable |
| `orderType` | Initially LIMIT | Immutable |
| `timeInForce` | GTC or GTD | Immutable |
| `originalQuantity` | Initially requested quantity | Immutable |
| `limitPrice` | Limit execution price | Immutable |
| `expiryAt` | Expiry timestamp for GTD orders | Immutable |
| `executedQuantity` | Cumulative executed quantity | Monotonically increases |
| `cumulativeExecutionValue` | Cumulative execution value | Monotonically increases |
| `remainingQuantity` | Original quantity minus executed quantity | Derived |
| `averageExecutionPrice` | Cumulative execution value divided by executed quantity | Derived |
| `status` | Current order lifecycle state | State transitions only |
| `createdAt` | Order creation timestamp | Immutable |
| `updatedAt` | Last order update timestamp | Mutable |

The Order Service maintains execution aggregates as a projection of authoritative execution records owned by the Execution Service.

### 3.1 Quantity Invariants

The following relationship must always hold:

`remainingQuantity = originalQuantity - executedQuantity`

The following constraints apply:

- `originalQuantity` must be greater than zero.
- `executedQuantity` must never be negative.
- `executedQuantity` must never exceed `originalQuantity`.
- `executedQuantity` can only increase through committed executions.
- `remainingQuantity` is derived and must never be independently modified.

We distinguish unexecuted quantity from open quantity:

- **Unexecuted quantity:** Quantity not yet executed, regardless of whether the order remains active.
- **Open quantity:** Quantity currently eligible for matching.

After cancellation or expiry, open quantity becomes zero even if unexecuted quantity remains positive.

### 3.2 Execution Value

For initial spot trading:

`executionValue = executionPrice × executionQuantity`

`cumulativeExecutionValue` is the sum of committed execution values.

`averageExecutionPrice` is derived as:

`cumulativeExecutionValue / executedQuantity`

When executed quantity is zero, average execution price is undefined.

Individual execution records remain authoritative in the Execution Service.

## 4. Supported Order Types and Side

### 4.1 Order Types

Initial implementation supports:

- LIMIT

Unsupported order types must be explicitly rejected.

Future order types such as MARKET, STOP and other advanced types are deferred.

### 4.2 Order Side

Supported sides:

- BUY
- SELL

BUY acquires the base asset by spending the quote asset.

SELL disposes of the base asset in exchange for the quote asset.

Short selling, borrowing and margin trading are deferred.

## 5. Time in Force

Initial implementation supports:

### 5.1 GTC — Good Till Cancelled

The order remains eligible for matching until:

- Fully executed.
- Successfully cancelled.
- Otherwise removed through an explicitly defined administrative action.

### 5.2 GTD — Good Till Date

The order remains eligible for matching until its specified expiry timestamp.

At expiry:

- The remaining unexecuted quantity is removed from matching eligibility.
- Previously committed executions remain valid.
- The order transitions to `EXPIRED`.

### 5.3 Time Rules

- Expiry timestamps are represented in UTC.
- GTC orders must not have an expiry timestamp.
- GTD orders must have an expiry timestamp.
- The authoritative Matching Engine sequence determines the outcome of expiry versus matching races.
- Expiry processing must be recoverable so missed scheduler events do not leave expired orders eligible indefinitely.

IOC and FOK are deferred for future order-type support.

## 6. Price and Quantity Precision

All price and quantity calculations must use exact decimal arithmetic.

- Use `BigDecimal`.
- Never use floating-point types for financial values.
- Price tick size and quantity step size are instrument-specific.
- Invalid increments must be rejected.
- Values must never be silently rounded to fit instrument constraints.
- Minimum quantity and minimum notional constraints must be validated.

The Matching Engine may adopt normalized integer tick representations internally if performance measurements justify doing so.

## 7. Validation Responsibilities

Validation is distributed across services according to ownership.

### 7.1 Order Service

Responsible for:

- Request structure validation.
- Account and instrument reference validation.
- Supported order type validation.
- Side validation.
- Quantity positivity and step-size validation.
- Price positivity and tick-size validation.
- GTC/GTD expiry field validation.
- Basic order business rules.

### 7.2 Risk Service

Responsible for:

- Account risk limits.
- Available risk capacity.
- Risk calculations.
- Reservation eligibility.
- Reservation creation and lifecycle.

### 7.3 Matching Engine

Responsible for:

- Matching command integrity.
- Order-book invariants.
- Trading eligibility.
- Instrument trading status.
- Trading-session eligibility.
- Matching and execution decisions.
- Authoritative activation and cancellation outcomes.

Each service must enforce its own invariants independently. Upstream validation is not a substitute for downstream validation.

## 8. Order Acceptance and Risk Approval

Order persistence and risk approval are separate operations.

The initial flow is:

1. Order Service validates the request.
2. Order Service persists the order in `RISK_PENDING`.
3. Order Service atomically records an `OrderSubmitted` event in its outbox.
4. Order Service returns `202 Accepted` with the order identifier and current status.
5. Risk Service asynchronously evaluates the order.
6. Risk Service creates a reservation or rejects the order.
7. Risk Service publishes the reservation outcome.
8. Order Service processes the outcome idempotently.
9. An approved order transitions to `PENDING_MATCHING`.
10. Order Service issues the matching command.
11. Matching Engine records and processes the command.
12. Order transitions to `OPEN` only after Matching Engine confirms activation.

No order may become eligible for matching without an active risk reservation.

Risk Service owns the reservation lifecycle. Order Service must not directly mutate reservation state.

A timeout or missing response does not imply risk rejection. The order remains pending until the authoritative outcome is established.

### 8.1 Cancellation During Risk Pending

An order in `RISK_PENDING` may be cancelled immediately by Order Service.

Order Service must:

1. Atomically transition the order to `CANCELLED`.
2. Record a risk cancellation event in its outbox.
3. Return success after the durable transaction commits.

Risk Service must maintain a durable per-order cancellation tombstone and serialize cancellation against reservation creation.

A late `OrderSubmitted` event must not result in a reservation being created for an already-cancelled order.

`CANCELLED` represents customer cancellation. `RISK_REJECTED` represents a risk decision.

## 9. Order Lifecycle

### 9.1 States

| State | Description |
|---|---|
| `RISK_PENDING` | Persisted and awaiting risk evaluation |
| `RISK_REJECTED` | Risk Service rejected the order |
| `PENDING_MATCHING` | Risk approved; awaiting Matching Engine activation |
| `OPEN` | Accepted and active in the order book |
| `PARTIALLY_FILLED` | Partially executed with remaining quantity |
| `CANCEL_PENDING` | Cancellation requested; awaiting authoritative outcome |
| `FILLED` | Fully executed |
| `CANCELLED` | Successfully cancelled |
| `EXPIRED` | GTD order expired |
| `REJECTED` | Rejected for a non-risk business reason |

`FILLED`, `CANCELLED`, `EXPIRED`, `RISK_REJECTED` and `REJECTED` are terminal states.

Terminal states cannot transition back to active states.

### 9.2 Normal Lifecycle

The normal lifecycle is:

`RISK_PENDING → PENDING_MATCHING → OPEN → PARTIALLY_FILLED → FILLED`

An order may transition directly from `OPEN` to `FILLED` if fully executed in one or more matching operations before any intermediate partial-fill state needs to be exposed.

### 9.3 Rejection

Two rejection categories exist:

- `RISK_REJECTED`: Risk Service rejected the reservation.
- `REJECTED`: Order was rejected for a non-risk business reason.

Every rejection must have a structured reason code.

Example reason codes:

- `INSUFFICIENT_RISK_CAPACITY`
- `INSTRUMENT_NOT_TRADABLE`
- `INVALID_ORDER_CONFIGURATION`
- `UNSUPPORTED_ORDER_TYPE`

Reason codes must be stable and extensible. Human-readable descriptions may accompany them.

Technical failures such as Kafka outages, database failures and temporary timeouts must not automatically transition an order to `REJECTED`.

## 10. Cancellation

Cancellation is an asynchronous operation once an order may have reached Matching Engine.

### 10.1 Cancellation Flow

1. User requests cancellation.
2. Order Service validates the request.
3. Order Service transitions the order to `CANCEL_PENDING`.
4. Order Service persists a cancellation command in its outbox.
5. Matching Engine processes cancellation through the instrument's authoritative sequence.
6. Matching Engine returns the authoritative outcome.
7. Order Service updates the order and cancellation request independently.

The initial cancellation API response returns `202 Accepted`, with:

- `orderId`
- `cancellationRequestId`
- `CANCEL_PENDING` status

A proposed normal completion target is three seconds, configurable. This is an operational target, not a correctness timeout.

If the result is delayed, the cancellation remains pending. Order Service must retry or reconcile using the same cancellation identity.

### 10.2 Cancellation Outcomes

If cancellation succeeds:

- No executions: order becomes `CANCELLED`.
- Partial executions: order becomes `CANCELLED`, preserving executed quantity and execution value.

If the order was already filled:

- Order remains `FILLED`.
- Cancellation request becomes `REJECTED`.
- Reason code is `ALREADY_FILLED`.

Cancellation must never reverse committed executions.

### 10.3 Cancellation Request Lifecycle

Cancellation requests have their own lifecycle:

| State | Description |
|---|---|
| `PENDING` | Awaiting Matching Engine outcome |
| `SUCCEEDED` | Remaining quantity successfully cancelled |
| `REJECTED` | Cancellation could not be completed |

Cancellation requests must have durable identifiers and support idempotent retries.

Order lifecycle and cancellation-request lifecycle are separate domain concepts.

### 10.4 Cancellation During Suspension

Cancellation remains available while an instrument is suspended or its trading session is closed.

Cancellation commands continue through the instrument sequencer even when matching is disabled.

## 11. Expiry

Expiry removes only the unexecuted remainder of an order.

For example, an order for 10 BTC with 4 BTC executed before expiry will retain those 4 BTC as committed executions. The remaining 6 BTC become ineligible for matching.

The final order status is `EXPIRED`, regardless of whether partial execution occurred.

No separate `PARTIALLY_FILLED_EXPIRED` state is required.

Expiry and cancellation are distinct outcomes and must remain distinguishable in order history.

### 11.1 Expiry Ordering

Expiry commands must enter the same instrument sequencing mechanism as matching and cancellation.

The authoritative sequence determines the outcome:

- Matching before expiry: execution remains valid.
- Expiry before matching: remaining quantity is removed.
- Previously committed executions are never reversed.

## 12. Instrument Configuration Changes

Every accepted order retains the instrument configuration version used during acceptance.

Configuration changes must not silently mutate existing orders.

If a new configuration makes existing orders incompatible:

- Existing executed quantities remain valid.
- Existing orders are not silently repriced or cancelled.
- Users may cancel affected orders and submit new orders.
- Administrative cancellation is supported where necessary.
- Instrument suspension may be used as a protective measure.

The policy for evaluating existing orders against incompatible configuration changes must be enforced by the Matching Engine.

## 13. Instrument Suspension and Trading Sessions

Instrument suspension and trading-session closure are different conditions, but both can prevent matching.

### 13.1 Suspension

When an instrument is suspended:

- New orders are rejected.
- Existing resting orders are preserved.
- Existing orders become ineligible for matching.
- Cancellation remains available.
- Administrative bulk cancellation is supported.
- On resumption, only orders valid under the applicable instrument configuration become eligible again.

Suspension is an instrument-level condition, not an order lifecycle state.

### 13.2 Trading Sessions

Trading schedules must support:

- Normal trading sessions.
- Exceptional closures.
- Special trading sessions.
- Extended sessions.
- Non-standard schedules such as Muhurat trading.

Matching Engine is authoritative for trading eligibility.

Order Service validation is an early rejection mechanism, not the final authority.

An order awaiting activation during suspension or session closure remains `PENDING_MATCHING`. It must not become active until matching eligibility is restored.

Cancellation must be serialized against activation.

## 14. Idempotency and Identifiers

### 14.1 Order Identifiers

- `orderId` must be globally unique and immutable.
- UUIDv7 is the proposed initial identifier format; final format remains an implementation decision.

### 14.2 Idempotency Keys

Idempotency keys are scoped to the account.

Multiple clients belonging to the same account share the same idempotency namespace. This includes phone, PC and API clients.

Rules:

- Same account, same key and same payload: return the original order.
- Same account, same key and different payload: return `409 Conflict`.
- Different accounts may use the same key.

Concurrent submissions using the same account and key must create at most one order. This requires durable, database-enforced uniqueness.

### 14.3 Retention

Idempotency mappings must be retained for the lifetime of the order and its relevant audit history.

They must survive restarts and deployments.

The mapping must not be deleted while the associated order or relevant audit history remains available.

## 15. Execution Accounting and Event Processing

The Execution Service owns authoritative execution records.

Order Service maintains an execution aggregate for order queries and history.

Execution processing must:

- Deduplicate executions.
- Validate the order association.
- Apply cumulative quantity and value changes.
- Update order status.
- Commit inbox deduplication and aggregate changes atomically.

Duplicate events must never double-count execution quantity or value.

## 16. Core Invariants

The following invariants must always hold:

1. Every order belongs to exactly one account and instrument.
2. `orderId` is globally unique and immutable.
3. Original quantity never changes.
4. Executed quantity never decreases.
5. Executed quantity cannot exceed original quantity.
6. Remaining unexecuted quantity equals original quantity minus executed quantity.
7. Only active and eligible orders may be matched.
8. An order cannot enter matching without an active risk reservation.
9. Matching Engine is authoritative for activation, matching and cancellation outcomes once an order may have reached it.
10. Terminal order states cannot transition back to active states.
11. Cancellation and expiry never reverse committed executions.
12. Instrument suspension and session closure prevent matching but do not automatically cancel resting orders.
13. Every state transition must be valid and auditable.
14. Duplicate events must not cause duplicate execution accounting or state transitions.
15. Order Service must not invent authoritative Matching Engine outcomes based on timeouts.

## 17. Explicitly Deferred

The following are outside the initial implementation scope:

- MARKET, STOP and other advanced order types.
- IOC and FOK time-in-force policies.
- Derivatives and futures.
- Short selling, borrowing and margin trading.
- Separate Instrument Service.
- Advanced order-book memory tiering.
- Automatic repricing or silent mutation of existing orders following configuration changes.

These may be revisited when business requirements or measured system constraints justify them.

## 18. Ownership Boundaries

| Responsibility | Owning Service |
|---|---|
| Customer order records and lifecycle projection | Order Service |
| Risk policies and reservations | Risk Service |
| Order book, sequencing and matching outcomes | Matching Engine |
| Authoritative execution records | Execution Service |
| Customer-facing order API | Order Service |

No service may directly mutate another service's owned data.

Cross-service state changes must happen through explicit contracts and durable event processing.
# FlowTrade Distributed Architecture

## 1. Purpose and Scope

### Purpose
The purpose of this document is to define the high-level architecture of FlowTrade. It describes the services that make up the systems, their responsibilities, the data they own and how they communicate with each other.

It also documents the architectural goals behind choosing a distributed system, along with the expected failure scenarios and how the system should behave when individual components become unavailable.

### Scope
This document focuses on service boundaries, data ownership, communication patterns, consistency requirements and system-wide reliability guarantees.

It does not cover implementation-level details such as database schemas, API specifications, technology-specific configurations, or internal algorithms. These will be addressed in separate technical design documents.  

## 2. Architecture Overview

Here is the overall flow of an order:

The client places an order, which is accepted by the Order Service. The order is then validated and saved in the Order Service database. This order is then sent to the Risk Service, where a risk evaluation is performed to determine whether the order satisfies the defined risk policies. Based on the evaluation result, a separate risk reservation operation is performed and persisted to reserve the necessary risk capacity for the order, ensuring that concurrent orders cannot consume the same capacity. The result of the risk evaluation is sent to the Order Service, where it decides whether to proceed or terminate the order based on the evaluation result. If the order passes the risk evaluation, the Order Service requests activation of the risk reservation. Once the reservation is confirmed as ACTIVE, the order becomes eligible for matching and is sent to the Matching Engine.

The Matching Engine creates an entry in its order book and performs partial or full matching based on available buy and sell orders. Once a match is found, the matching decision is durably committed by the Matching Engine. This committed matching decision is then sent to the Execution Service. The Execution Service is responsible for persisting the already committed matching decision and publishing a TradeExecuted event to both the Order Service and Portfolio Service, where the respective trade outcomes are persisted and reflected in their own states.

Kafka is the primary asynchronous event-distribution mechanism between services. Since message delivery can happen more than once, the system must handle at-least-once delivery using mechanisms such as stable event IDs, consumer inbox/idempotency, transactional outbox, retries, and reconciliation.

Not all operations in the system rely on eventual consistency. Each service maintains transactional consistency within its own data boundary. For example, order and outbox persistence happen within an atomic database transaction, risk reservation is performed as an atomic operation, matching decisions are sequential and deterministic within the order book, and execution persistence is transactional and idempotent.

However, when state changes need to propagate across services through asynchronous events, eventual consistency applies. For example, Portfolio Service consuming trade events and Order Service consuming execution events may temporarily have states that have not yet caught up with the latest committed changes. The architecture must therefore handle asynchronous processing, retries, duplicate events, and temporary inconsistencies while ensuring that services eventually converge to the correct state.

## 3. Service Boundaries and Ownership

| Service | Responsibility | Owns | Does not own |
|---|---|---|---|
| Order Service | Manages Order Lifecycle | Order records, order status, order-related risk status, idempotency records | Risk decisions, risk reservations, matching, portfolio balances and positions |
| Risk Service | Evaluates risk and manages risk capacity and reservations |	Risk policies, risk calculations, risk limits, available risk capacity, reservation lifecycle	| Order records, order lifecycle/status, matching, portfolio balances |
| Matching Engine	| Matches buy and sell orders according to matching rules	| Live order books, matching decisions, matching journal/WAL, command-processing idempotency records | Customer order records, order lifecycle, risk reservations, portfolio balances, durable execution records |
| Trade Execution Service |	Durably records committed executions and publishes trade events	| Execution/trade records, execution IDs, execution event outbox | Customer order records, order lifecycle, risk reservations and evaluations, portfolio balances |
| Portfolio Service | Consumes committed trade events and maintains customer financial positions | Customer balances, asset positions, portfolio ledger/accounting records, event-processing idempotency records | Customer order records, order lifecycle, risk reservations and evaluations, authoritative execution records |
| API Gateway	| Provides a single client-facing entry point and routes requests to backend services	| Request authentication, authorization enforcement, rate limiting, request filtering, routing, resilience | Order, Risk, Matching, Execution and Portfolio business state |
| Market Data Service |	Ingests, normalizes and distributes market data |	External market-feed ingestion, normalized quotes/prices, market-data caching and distribution | Order lifecycle, risk reservations, matching decisions, execution records, portfolio balances |

Below is the consolidated version of Section 4. It incorporates our decisions so far and keeps implementation-level details out of the architecture document.

One correction reflected here: **Risk Service owns reservations, and Order Service persists orders independently of risk evaluation.**

## 4. Order Lifecycle

### 4.1 Lifecycle States

An order progresses through a defined set of states during its lifetime.

The initial state model is:

- `RECEIVED`: Order request has been received by Order Service.
- `RISK_PENDING`: Order has been persisted and is awaiting risk evaluation.
- `RISK_REJECTED`: Risk evaluation rejected the order.
- `PENDING_MATCHING`: Risk evaluation succeeded, and the order is awaiting acceptance by Matching Engine.
- `OPEN`: Matching Engine accepted the order into its order book.
- `PARTIALLY_FILLED`: A portion of the order quantity has been executed.
- `FILLED`: The entire order quantity has been executed.
- `CANCEL_PENDING`: A cancellation request has been submitted and is awaiting processing by Matching Engine.
- `CANCELLED`: The order was cancelled before any quantity was executed.
- `PARTIALLY_FILLED_CANCELLED`: The remaining unexecuted quantity was cancelled after partial execution.

The lifecycle state is maintained by Order Service. Other services maintain their own authoritative state for the operations they own.

### 4.2 State Transitions

The following diagram represents the expected order state transitions.

stateDiagram-v2
    [*] --> RECEIVED
    RECEIVED --> RISK_PENDING

    RISK_PENDING --> RISK_REJECTED: Risk rejected
    RISK_PENDING --> PENDING_MATCHING: Risk reservation active

    PENDING_MATCHING --> OPEN: Accepted by Matching Engine

    OPEN --> PARTIALLY_FILLED: Partial execution
    OPEN --> FILLED: Full execution

    PARTIALLY_FILLED --> PARTIALLY_FILLED: Additional execution
    PARTIALLY_FILLED --> FILLED: Remaining quantity executed

    OPEN --> CANCEL_PENDING: Cancellation requested
    PARTIALLY_FILLED --> CANCEL_PENDING: Cancellation requested

    CANCEL_PENDING --> CANCELLED: No quantity executed
    CANCEL_PENDING --> PARTIALLY_FILLED_CANCELLED: Some quantity executed

An order may have multiple executions during its lifetime. Each execution contributes to the cumulative executed quantity until the order is fully filled or its remaining quantity is cancelled.

Executed quantities cannot be reversed through order cancellation. Cancellation applies only to the remaining unexecuted quantity.

### 4.3 Distributed Processing

Order processing involves multiple independently deployed services. Each service is responsible for persisting and maintaining its own state, with asynchronous communication through Kafka.

The order submission and processing workflow is as follows:

1. The client submits an order to Order Service.
2. Order Service validates the request and checks its idempotency key.
3. Order Service persists the order with an initial status of `RISK_PENDING`. The order record and an `OrderSubmitted` event are persisted atomically using the transactional outbox pattern.
4. The outbox publisher publishes `OrderSubmitted` to Kafka.
5. Risk Service consumes the event, evaluates the order against applicable risk policies and attempts to create a risk reservation.
6. If risk evaluation succeeds, Risk Service atomically persists an active reservation and a corresponding `RiskReservationUpdated` event in its outbox. If evaluation fails, it persists the rejection outcome and corresponding event.
7. Risk Service publishes the reservation outcome through Kafka.
8. Order Service consumes `RiskReservationUpdated` and updates its local order state. If the reservation is active, the order moves to `PENDING_MATCHING`. If risk evaluation is rejected, the order moves to `RISK_REJECTED`.
9. For an approved order, Order Service persists a matching command in its outbox as part of the same transaction that records the reservation outcome.
10. The matching command is published to Kafka and consumed by Matching Engine.
11. Matching Engine durably records the command, processes the order against its order book and publishes the resulting matching outcomes.
12. Trade Execution Service consumes committed execution results, persists the execution records and publishes `TradeExecuted` events.
13. Order Service consumes execution events and updates the order's executed quantity and lifecycle status.
14. Portfolio Service independently consumes `TradeExecuted` events and updates customer balances and positions.

The client may receive `202 Accepted` with the order ID and `RISK_PENDING` status after the order is durably persisted, without waiting for risk evaluation or matching to complete.

An order is eligible for matching only after Risk Service has successfully created an active reservation and Order Service has durably recorded that outcome.

### 4.4 Cancellation

Order cancellation is initiated through Order Service but executed by Matching Engine, which is authoritative for the order book and its remaining executable quantity.

The cancellation workflow is:

1. Client submits a cancellation request to Order Service.
2. Order Service validates the request and moves the order to `CANCEL_PENDING`.
3. Order Service publishes a cancellation command through its transactional outbox.
4. Matching Engine processes the cancellation command in the same ordered processing context as other commands for that instrument.
5. Matching Engine determines the remaining cancellable quantity and removes it from the order book.
6. Matching Engine publishes the cancellation result.
7. Order Service consumes the result and updates the order status.
8. Order Service requests Risk Service to adjust or release the corresponding risk reservation.

Cancellation and matching operations must be serialized for an individual order book to avoid inconsistent outcomes.

If matching occurs before cancellation is processed, the resulting execution remains committed and only the remaining quantity can be cancelled. If cancellation is processed first, the cancelled quantity cannot participate in subsequent matching.

Risk reservation adjustments and releases are owned by Risk Service. Order Service does not directly modify reservation state.

### 4.5 Idempotency and Ordering

All asynchronous order-processing operations must be safe against duplicate delivery and retries.

Order Service uses a durable idempotency mechanism to ensure that repeated client requests with the same idempotency key do not create duplicate orders. Reusing an idempotency key with different request parameters is rejected.

Service-to-service events carry unique event identifiers. Consumers maintain durable processing records to prevent duplicate business operations. Business state changes and event-processing records must be committed atomically within the consumer's database transaction.

Risk reservation updates carry a stable reservation identifier and monotonically increasing reservation version. Order Service validates the reservation identity and version before applying an update, preventing stale events from overwriting newer reservation state.

Matching commands carry stable command identifiers. Matching Engine durably records command-processing status and returns the existing result when a previously processed command is received again.

Commands affecting the same instrument are processed in a defined order to preserve matching correctness, including price-time priority and cancellation ordering. Operations for independent instruments may be processed concurrently.

Temporary communication failures must not result in duplicate orders, reservations, matching decisions or executions. Transactional outboxes, consumer idempotency, retries and reconciliation are used to ensure reliable processing across service boundaries.


## 5. Risk Management

## 6. Matching Engine

## 7. Trade Execution

## 8. Portfolio and Consistency

## 9. Failure Handling and Recovery

## 10. Distributed Systems Invariants

## 11. Open Decisions
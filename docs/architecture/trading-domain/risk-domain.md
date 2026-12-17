# FlowTrade Risk Domain

## 1. Purpose and Scope

### Purpose

This document defines the Risk Service domain model, reservation lifecycle, account-level risk invariants, and responsibilities within FlowTrade.

It establishes the business rules that govern risk evaluation and reservation management independently of implementation details.

### Scope

The initial implementation focuses on spot trading with limit orders.

The Risk Service is responsible for:

- Evaluating whether an account can accept additional risk.
- Managing account-level risk capacity.
- Creating and maintaining order-specific reservations.
- Tracking exposure resulting from executed trades.
- Enforcing account-level risk limits.
- Processing execution, cancellation, and expiry outcomes.
- Maintaining risk decisions and reservation history.

Advanced margin models, derivatives, lending, and sophisticated portfolio risk calculations are outside the initial implementation scope.

---

## 2. Domain Ownership

### 2.1 Risk Service

Risk Service is the authoritative owner of:

- Risk policies and calculations.
- Account risk limits.
- Account risk state.
- Risk exposure calculations.
- Reservation creation and lifecycle.
- Reservation adjustments and releases.
- Risk decision history.

Only Risk Service can create, modify, or release reservations.

Other services communicate business facts through events or commands. Risk Service independently determines how those facts affect reservations and account risk.

### 2.2 Dependencies and Service Responsibilities

| Service | Responsibility |
|---|---|
| Order Service | Owns customer-facing orders and publishes order lifecycle events. |
| Matching Engine | Owns matching decisions and provides authoritative execution and cancellation outcomes. |
| Trade Execution Service | Owns durable execution records and publishes execution events. |
| Portfolio Service | Owns balances, positions, and financial ledger. |
| Market Data Service | Owns market-data publication. |
| Risk Service | Owns risk evaluation, reservations, exposure, and account risk decisions. |

Risk Service consumes relevant events from these services and maintains the state necessary for risk calculations.

Risk Service must not directly modify another service's data.

---

## 3. Risk Domain Concepts

### 3.1 Account Risk Capacity

Account risk capacity represents the maximum permitted risk exposure for an account under its active risk policy.

Risk Service evaluates all relevant reservations and executed exposure at the account level.

Individual orders cannot be evaluated independently without considering other commitments belonging to the same account.

### 3.2 Reservation

A reservation represents risk capacity committed to an outstanding order.

Every reservation is associated with an immutable `orderId` and an account.

A reservation is created only after successful risk evaluation.

A reservation must not be considered active until its creation is durably committed by Risk Service.

### 3.3 Executed Exposure

Executed exposure represents risk resulting from committed executions.

Execution of an order does not automatically make the corresponding amount available for another order.

The executed portion transitions from outstanding reservation accounting into executed exposure accounting.

The precise exposure calculation depends on the applicable risk policy.

### 3.4 Available Capacity

Available capacity represents the capacity that can safely be committed to additional risk.

Conceptually:

`Available Capacity = Risk Capacity - Outstanding Reservations - Executed Exposure`

This is a simplified conceptual model. Actual calculations may incorporate asset valuation, existing positions, liabilities, and policy-specific risk adjustments.

---

## 4. Reservation Invariants

### 4.1 Concurrent Reservation Safety

Concurrent reservation requests must not cause an account to exceed its permitted capacity through race conditions.

Risk Service must ensure that:

- Capacity validation and reservation creation are logically atomic.
- Concurrent decisions use a consistent account-level view of capacity and exposure.
- A committed reservation is visible to subsequent risk decisions.
- Failed transactions do not leave partially created reservations or incorrectly consumed capacity.

The specific database locking and transaction mechanism is an implementation decision.

### 4.2 Reservation Idempotency

Reservation operations must be idempotent.

- Every reservation request has a stable identity.
- Repeated requests with the same identity and payload return the original decision.
- Reuse of an identity with a different payload is rejected.
- Duplicate events must not create additional reservations.
- Idempotency records must survive process restarts and deployments.

### 4.3 Partial Execution

When an order is partially executed:

- The reservation corresponding to the executed quantity is adjusted.
- The remaining unexecuted quantity continues to have its reservation.
- Executed exposure is accounted for separately.
- Execution processing must not release capacity that remains committed as exposure.

Reservation adjustment and execution deduplication must happen atomically.

### 4.4 Cancellation and Expiry

When an order is cancelled or expires:

- Only the reservation associated with the unexecuted quantity is released.
- Executed exposure remains accounted for.
- Cancellation does not reverse committed executions.
- The final matching outcome determines the authoritative unexecuted quantity.

Risk Service owns the reservation release decision.

Order Service does not directly request or perform reservation mutations.

### 4.5 Reservation Terminality

A reservation in `RELEASED` state is terminal.

- It cannot be reactivated.
- Delayed or duplicate events cannot recreate it.
- A new order requires a new `orderId` and a new reservation.

Rejected reservation decisions are also persisted and do not consume reserved capacity.

---

## 5. Reservation Lifecycle

### 5.1 Reservation States

| State | Description |
|---|---|
| `ACTIVE` | An outstanding reservation exists. |
| `RELEASED` | No reservation remains. |
| `REJECTED` | The reservation request was rejected. |

Execution progress is represented through reservation amounts rather than additional reservation states.

### 5.2 Reservation Amounts

The reservation model tracks:

- Original reserved amount.
- Remaining reserved amount.
- Executed exposure amount, maintained as part of account exposure accounting.

The remaining reserved amount decreases as executions occur or outstanding quantities are cancelled or expired.

A reservation transitions to `RELEASED` when no reserved amount remains.

A fully executed order has no remaining reservation, but its resulting exposure remains accounted for.

### 5.3 Rejected Decisions

Risk Service persists rejected reservation decisions.

A rejected decision should retain:

- Order ID.
- Reservation or decision ID.
- Rejection reason.
- Decision timestamp.
- Relevant risk policy version.

This provides durable idempotency, traceability, and auditability.

---

## 6. Event Processing and Consistency

### 6.1 At-Least-Once Delivery

FlowTrade uses at-least-once event delivery.

Risk Service must not depend on receiving each event exactly once.

Every event that can affect reservation or exposure accounting must have a stable identity.

Risk Service maintains durable deduplication records.

Event deduplication and corresponding business-state changes must happen within the same database transaction.

### 6.2 Out-of-Order Events

Events affecting the same order may arrive out of order.

Risk Service must not assume that receiving a cancellation event means it has already received all preceding execution events.

Matching Engine provides authoritative matching-state information, including:

- Cumulative executed quantity.
- Final unexecuted quantity.
- Monotonically increasing matching-state version.

Risk Service uses this information to determine the correct remaining reservation.

Stale matching-state updates must not reverse newer state.

Individual execution records remain necessary for authoritative exposure accounting. Matching-state snapshots do not replace execution records.

### 6.3 Consistent Account-Level Decisions

Concurrent risk decisions must use a consistent account-level view of:

- Available balances.
- Existing reservations.
- Executed exposure.
- Applicable risk limits.
- Relevant valuation data.

A balance or exposure update must not race with reservation creation in a way that permits incorrect capacity allocation.

The exact synchronization and transaction mechanism is deferred to implementation design.

---

## 7. Account Risk State

### 7.1 States

Initial account risk states:

| State | Description |
|---|---|
| `NORMAL` | Account is within its permitted risk limits. |
| `OVER_LIMIT` | Account exposure exceeds its permitted risk limits. |

Account risk state is owned by Risk Service.

It is independent of individual reservation states.

### 7.2 Over-Limit Handling

An account can become over-limit when:

- Risk limits are reduced.
- Executed exposure increases.
- Valuation changes increase calculated exposure.
- Other risk-policy changes affect permitted capacity.

When an account becomes over-limit:

1. Risk Service marks the account `OVER_LIMIT`.
2. New risk-increasing orders are rejected.
3. Validated risk-reducing orders remain permitted.
4. Existing reservations are not silently invalidated.
5. Existing orders are not automatically cancelled using a hardcoded rule.
6. A separately defined risk policy determines remediation when necessary.

An account returns to `NORMAL` when its exposure falls within permitted limits.

### 7.3 Risk-Reducing Orders

Risk-reducing orders may be accepted while an account is over-limit.

Risk Service must validate that the proposed order genuinely reduces exposure.

An order must not be considered risk-reducing merely because of its side.

For example, a SELL order must not be accepted as risk-reducing if the account does not own the relevant asset and the order would introduce additional exposure.

---

## 8. Risk Service Availability and Recovery

### 8.1 Risk Pending Orders

Order Service persists an accepted order before risk evaluation.

The order remains in `RISK_PENDING` until Risk Service returns a durable decision.

An order in `RISK_PENDING`:

- Has not been risk-approved.
- Does not have an active reservation.
- Must not be forwarded to Matching Engine.

### 8.2 Bounded Admission

Order Service may continue accepting orders during a Risk Service outage while pending capacity remains healthy.

Orders are persisted durably and remain in `RISK_PENDING`.

When configured safety thresholds are reached, Order Service applies backpressure or throttles new submissions.

Pending orders are not silently discarded.

### 8.3 Risk Pending TTL

Risk Pending TTL defines how long an order may remain pending risk evaluation.

The TTL starts when Order Service durably persists the order.

During recovery:

- Orders within the effective deadline may be submitted to Risk Service.
- Orders past the effective deadline are cancelled instead of submitted for new risk approval.

Resubmission must use the original order identity and idempotency information.

### 8.4 External Business Deadlines

An order may have an optional `expiresAt` timestamp representing an external business deadline.

The effective risk-pending deadline is the earlier of:

- Order persistence time plus Risk Pending TTL.
- External business expiry, when present.

Conceptually:

`effectiveExpiry = min(persistedAt + riskPendingTTL, expiresAt)`

When no external deadline exists, the internal Risk Pending TTL applies.

GTC orders without an external business deadline remain supported.

### 8.5 Cancellation Tombstones

Risk Service maintains durable cancellation tombstones for orders cancelled before risk evaluation completes.

A delayed `OrderSubmitted` event must not create a reservation for an order that has already been cancelled.

Cancellation tombstones are authoritative; in-memory caches may only accelerate lookups.

### 8.6 Reconciliation

Generalized reservation reconciliation and automated repair policies are deferred.

The initial implementation must preserve durable state and idempotency so that reconciliation can be introduced without changing domain ownership.

---

## 9. Market Data and Valuation

### 9.1 Market Data Ownership

Market Data Service owns market-data publication.

Risk Service consumes market-data events and maintains its own local market-data view.

Risk Service does not synchronously query Market Data Service for every reservation request.

### 9.2 Risk Valuation

Risk Service owns:

- Asset valuation for risk purposes.
- Exposure calculations.
- Reservation calculations.
- Risk policy application.

Order Service does not independently calculate or maintain risk exposure.

### 9.3 Initial Implementation

The initial implementation supports spot trading with limit orders.

Initial reservation calculations use:

- BUY: quote-currency capacity based on limit price and quantity.
- SELL: base-currency capacity based on quantity.

This is the initial simplified reservation model, not a permanent restriction on future risk calculations.

More sophisticated valuation and exposure models may consume market data and account portfolio information.

### 9.4 Stale Market Data

Risk Service must define how stale or unavailable market data affects risk decisions.

It must not blindly approve risk-increasing orders using stale valuations.

Exact freshness thresholds and fallback policies are deferred.

---

## 10. Risk Policy Versioning

Every risk decision records the policy or model version used.

Existing reservations retain the policy version under which they were created.

New orders use the currently active policy version.

A policy change does not silently modify existing reservations.

Revaluation or migration of existing reservations requires an explicit controlled process.

Emergency risk controls may restrict accounts or initiate remediation independently of normal policy migration.

---

## 11. Deferred Design and Implementation Decisions

The following are intentionally deferred:

1. Exact database locking and transaction strategy.
2. Database schema and numeric precision.
3. Detailed risk calculation formulas.
4. Sophisticated margin and portfolio risk models.
5. Reconciliation workers and repair strategies.
6. Market-data freshness thresholds and fallback behaviour.
7. Risk remediation and cancellation policies.
8. Risk policy migration and revaluation procedures.
9. Detailed operational audit and administrative controls.

These decisions should be addressed in implementation design or subsequent domain refinements without changing the ownership and correctness invariants established here.

---

## 12. Core Domain Principles

The Risk Service must preserve the following principles:

1. Risk Service is the sole authority for risk decisions and reservation lifecycle.
2. Reservations are account-level capacity commitments associated with individual orders.
3. Concurrent decisions must not over-allocate account capacity.
4. Executed exposure must not be mistaken for released reservation capacity.
5. Cancellation and expiry release only unexecuted commitments.
6. At-least-once event delivery must not cause duplicate accounting.
7. Out-of-order events must not produce incorrect reservation adjustments.
8. Account risk state is independent of individual reservation state.
9. Risk-reducing operations remain possible when an account is over-limit, subject to validation.
10. Risk decisions must use a consistent account-level view of financial state and exposure.
11. Risk valuation belongs to Risk Service; market-data publication belongs to Market Data Service.
12. Risk policy changes must not silently alter existing reservations.

These principles define the correctness boundary for the FlowTrade Risk Service.
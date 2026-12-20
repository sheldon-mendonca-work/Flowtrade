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

- The incoming order is completely filled.
- No eligible resting orders remain.
- A matching rule prevents further execution.

### 3.5 Partial Fills

When an incoming order is partially filled:

- Executed quantity is updated.
- Remaining quantity is retained.
- The unfilled remainder rests in the order book if its time-in-force permits.
- The remainder retains its original priority sequence.
- The order is represented as partially filled in the relevant order lifecycle projection.

Remaining quantity is derived as:

`remainingQuantity = originalQuantity - executedQuantity`

### 3.6 Self-Trade Prevention

Self-trade prevention is enforced by the Matching Engine.

The Order Service supplies the immutable account ID associated with each order.

When an incoming order encounters a resting order belonging to the same account:

- The Matching Engine prevents the conflicting execution.
- The entire remaining incoming quantity is cancelled.
- Previously committed executions remain valid.
- The resting order remains in the book.

STP is evaluated as part of the authoritative matching operation, not through a separate preflight check.

The initial policy is cancel incoming remainder. Configurable policies are deferred.

---

## 4. Instrument Eligibility

### 4.1 Instrument Configuration

Each instrument has a versioned configuration.

The Matching Engine uses the applicable instrument configuration to validate matching eligibility.

Historical configuration versions must remain immutable and retrievable for deterministic replay.

### 4.2 Trading Session Closure

During normal trading session closure:

- Existing resting orders remain persisted.
- Existing orders cannot execute.
- Cancellation remains permitted.
- New orders are rejected.

### 4.3 Emergency Suspension

During emergency suspension:

- Existing resting orders remain persisted.
- Existing orders cannot execute.
- Cancellation remains permitted.
- New orders are rejected.
- Administrative cancellation remains available.

### 4.4 Resumption

When an instrument resumes trading:

- Existing eligible orders become eligible for matching again.
- Original price-time priority is preserved.
- Priority is not reassigned.
- Orders must satisfy the applicable eligibility rules.

The Matching Engine is authoritative for trading eligibility.

Suspension and resumption are sequenced events.

---

## 5. Time-in-Force and Expiration

### 5.1 GTC

Good Till Cancelled orders remain active until:

- Completely filled.
- Successfully cancelled.
- Otherwise explicitly terminated by an authorized system operation.

### 5.2 GTD

Good Till Date orders have an explicit expiry timestamp.

Expiry processing:

1. An expiry scheduler detects the deadline.
2. It submits an expiry command.
3. The Sequencer assigns an authoritative sequence number.
4. The Matching Engine processes expiry in sequence with matching and cancellation.
5. The remaining quantity is removed.
6. The order becomes expired.

Previously committed executions are preserved.

### 5.3 Expiry Race

If matching and expiry race, authoritative sequencing determines the result.

The scheduler's wall-clock timestamp alone does not determine the final outcome.

The scheduler must support recovery and retry without generating duplicate expiry effects.

---

## 6. Cancellation and Replacement

### 6.1 Cancellation

Cancellation is processed through the Matching Engine's authoritative sequencing mechanism.

The Matching Engine serializes cancellation against matching.

If matching commits first:
- The execution remains committed.
- Cancellation applies to the remaining quantity.

If cancellation commits first:
- The order is removed from the book.
- Subsequent matching cannot execute it.

### 6.2 Order Replacement

Modification is implemented as cancel plus a new order.

The replacement:

- Receives a new order ID.
- Requires a fresh risk reservation.
- Receives a new matching sequence.
- Loses the original order's time priority.

Replacement proceeds only after successful cancellation.

If the original order fills before cancellation, replacement must not proceed.

Replacement is not atomic. A temporary period without an active order is acceptable.

---

## 7. Sequencing and Command Processing

### 7.1 Sequencer

The Sequencer assigns authoritative sequence numbers to matching commands.

The initial architecture uses one logical active Sequencer per instrument partition.

Different instruments can sequence independently.

The Sequencer and Matching State Machine are separate logical components, even if initially deployed in the same process.

### 7.2 Sequence Invariants

- Sequence numbers are monotonically increasing per instrument.
- Sequence numbers are never reused.
- Each command receives at most one sequence number.
- Retries retain their original command identity and sequence.
- A sequence number identifies one immutable command.
- The Matching State Machine never applies N+1 before N.

### 7.3 Concurrent Requests

Concurrent requests have no natural ordering.

The request that wins the authoritative sequencing operation receives the earlier sequence.

Real-time ordering must be respected when one operation completes before another begins.

### 7.4 Durability

A sequence assignment is acknowledged only after the command and its sequence association are durably recorded.

Every acknowledged sequence must be recoverable after a crash.

Sequence assignment and durable command recording form one logical operation.

Group commit and batching may be used to improve throughput without weakening durability guarantees.

### 7.5 Sequence Gaps

The Matching State Machine must never silently skip a missing sequence.

If a gap occurs:

- Processing for that instrument pauses.
- Missing commands are recovered or redelivered.
- Other independent instrument partitions continue operating.
- Unrecoverable gaps trigger controlled recovery and reconciliation.

---

## 8. Matching Command Idempotency

Every matching command has a globally unique command ID.

Matching Engine performs durable command deduplication.

The partition-local lookup key is:

`(instrumentId, commandId)`

Rules:

- Same command ID and same payload: return the original result.
- Same command ID and different payload: reject as an integrity violation.
- Duplicate delivery must never create duplicate resting orders or executions.
- Deduplication state must survive snapshots, recovery and journal compaction.

An in-memory cache may accelerate lookup but cannot be the authoritative deduplication mechanism.

---

## 9. Matching Commit and Atomicity

### 9.1 Trade Commitment

A trade becomes committed when its matching outcome is durably recorded in the authoritative journal.

Execution Service acknowledgement is not required for matching finality.

### 9.2 Atomic Matching Outcomes

One incoming command may produce multiple executions.

All executions and corresponding order-book mutations generated by that matching operation must be committed atomically.

Recovery must never expose a partially committed matching operation.

The implementation must also prevent partially mutated in-memory state from becoming externally visible before durable commit succeeds.

### 9.3 Execution Identity

Every execution has a globally unique, immutable execution ID.

Each execution:

- Belongs to exactly one instrument.
- Has exactly one buyer and one seller.
- Has one execution price.
- Has one execution quantity.

Multi-leg and basket trades are deferred.

### 9.4 Execution Finality

Once committed:

- The matching outcome cannot be rolled back.
- The execution identity remains stable.
- The execution becomes eligible for publication.
- Downstream delivery failures cannot undo the matching decision.

---

## 10. Matching Journal and Recovery

### 10.1 Authoritative Journal

The Matching Engine maintains a durable journal of commands and committed outcomes.

The journal records sufficient information to:

- Recover order-book state.
- Reconstruct command deduplication.
- Reconstruct matching outcomes.
- Identify pending downstream publication.
- Recover delivery progress.
- Support deterministic replay.

The initial journal technology remains an implementation decision.

Kafka may be evaluated as part of the initial architecture, but its guarantees must be validated against the required sequencing, durability, fencing and recovery semantics.

A custom WAL and custom replication protocol are deferred.

### 10.2 Snapshotting

Snapshots represent a logically consistent order-book state at a specific sequence boundary.

Every snapshot records its `lastAppliedSequenceNumber`.

Snapshot invariants:

- No mixed state across sequence boundaries.
- Snapshot creation may overlap with processing if consistency is preserved.
- Snapshot creation is triggered by both command volume and elapsed time.
- Overlapping snapshot jobs should be avoided.
- Previous verified snapshots are retained until newer snapshots are verified.

Exact frequency and thresholds are determined through benchmarking.

### 10.3 Recovery

Recovery proceeds as follows:

1. Establish exclusive partition ownership using fencing.
2. Load the latest verified snapshot.
3. Replay journal entries after the snapshot boundary.
4. Reconstruct deduplication and publication state.
5. Verify recovered sequence and state.
6. Resume only after recovery is complete and safe.

### 10.4 WAL Retention

WAL entries are not deleted immediately after processing or publication.

Before cleanup:

- A consistent snapshot must be created.
- The snapshot must be copied to durable storage.
- Snapshot persistence and usability must be verified.
- Required downstream delivery obligations must be satisfied.
- Deduplication information must remain available.
- A configurable recovery and reconciliation safety window must be preserved.

Execution history retention is independent of WAL retention.

### 10.5 Corruption

If journal corruption is detected:

- Halt the affected instrument partition.
- Do not skip corrupted entries.
- Preserve corrupted data for investigation.
- Attempt recovery from verified replicas or backups.
- Initiate controlled reconciliation if necessary.
- Resume only after consistency is established.

Other healthy instrument partitions continue operating independently.

Correctness takes priority over availability for the affected instrument.

---

## 11. Deterministic Replay

Replay must reproduce the same matching outcomes from the same initial state and ordered commands.

Determinism must not depend on:

- Wall-clock timing.
- Thread scheduling.
- Random values.
- Unrecorded external state.
- Current configuration replacing historical configuration.

Instrument configuration versions and matching rule versions must be identifiable, immutable and retrievable.

Snapshots and journal entries retain the relevant version references.

Historical versions must remain available for as long as corresponding recovery or replay operations may require them.

---

## 12. Downstream Outcome Publication

### 12.1 Matching Outcome Stream

Every processed matching command produces a durable outcome, including commands that produce no execution.

The outcome stream allows downstream services to distinguish:

- A command that legitimately produced no execution.
- A missing or delayed outcome.
- A command that produced one or more executions.

The WAL remains the authoritative matching record.

Kafka is used as the downstream distribution mechanism, not as an independent source of matching truth.

### 12.2 Publication

Committed outcomes are published in instrument sequence order.

Publication must be retryable and idempotent.

The implementation may derive the outcome stream directly from the WAL or use an outbox-like mechanism. This is deferred to implementation design.

### 12.3 Independent Delivery

Matching state recovery does not require all outstanding execution deliveries to be acknowledged.

Committed outcomes are retried independently.

Undelivered outcomes must remain durable.

Matching must apply bounded backpressure when delivery backlog threatens safe capacity.

---

## 13. Execution Delivery and Acknowledgements

Three milestones must be distinguished:

| Milestone | Meaning |
|---|---|
| Matching commit | Matching outcome durably recorded in WAL |
| Kafka publication | Outcome durably accepted by Kafka |
| Execution persistence | Execution Service durably persists execution and outbox event |

Each stage has independent progress tracking.

Acknowledgements must be idempotent.

Execution Service acknowledgement confirms durable persistence, not merely message receipt.

Portfolio processing does not block Execution Service persistence acknowledgement.

Matching commit progress, publication progress and execution persistence progress must never be conflated.

---

## 14. Backpressure and Overload

The Matching Engine uses bounded admission and backlog controls.

### 14.1 Overload Handling

- Continue matching within safe capacity.
- Alert when warning thresholds are crossed.
- Apply backpressure as backlog approaches maximum capacity.
- Stop accepting new matching commands for affected instruments when continuing becomes unsafe.
- Resume when backlog falls below a lower recovery threshold.

### 14.2 Independent Instrument Partitions

Backpressure should be isolated to affected instruments wherever possible.

A hot instrument cannot simply be split across independent matching engines without compromising global price-time priority.

### 14.3 Order Acceptance vs Matching Admission

Order Service and Matching Engine have independent admission controls.

Order Service may durably accept an order while Matching is overloaded, leaving it pending matching.

Already accepted orders must not be silently discarded because of downstream overload.

### 14.4 Retry Policy

Transient failures use bounded automatic retries with exponential backoff and jitter.

Retry exhaustion triggers:

- Immediate user notification.
- A user-facing processing-delayed status.
- Immediate reconciliation.
- Operational alerting.
- Cancellation availability where supported.

Unknown matching outcomes must not be treated as definite failures.

Risk reservations remain active until the authoritative outcome is established.

---

## 15. Execution Service Ownership

Execution Service exclusively owns durable execution and trade records.

It is responsible for:

- Execution persistence.
- Execution idempotency.
- Execution transactional outbox.
- Downstream execution publication.

Portfolio owns financial balances, positions and ledger.

Risk owns reservations and risk capacity.

Matching Engine owns matching decisions and order-book state.

---

## 16. Cross-Service Failure and Recovery

Each service owns recovery of its own authoritative state.

Matching Engine is responsible for:

- Order-book correctness.
- Matching journal recovery.
- Matching outcome publication.
- Unacknowledged execution delivery.
- Partition ownership and fencing.

Execution Service is responsible for:

- Durable execution persistence.
- Execution deduplication.
- Outbox publication.

Risk Service is responsible for reservation consistency.

Portfolio Service is responsible for ledger and projection consistency.

A service's recovery must not assume that all downstream services are fully caught up.

Cross-service reconciliation must establish consistency without rolling back committed matching decisions.

---

## 17. Execution Corrections and Immutability

### 17.1 Immutable Execution Records

Committed execution records are immutable.

Corrections must never overwrite or delete original execution records.

### 17.2 Compensating Records

Corrections are represented by separate compensating records.

Each correction references the original execution.

Financial corrections do not automatically restore the original order-book state.

Trading-side remediation is a separate controlled operation.

### 17.3 Authorization

Execution corrections require explicit authorization.

Every correction records:

- Reason.
- Actor.
- Timestamp.
- Original execution reference.

Automated reconciliation may detect discrepancies but cannot independently authorize financial corrections.

### 17.4 Retention

Committed execution history is not deleted through ordinary application workflows.

Execution and correction records follow applicable retention requirements.

Older records may be archived, provided audit and reconciliation queries remain supported.

Exact retention periods are deferred until compliance requirements are established.

---

## 18. Deferred Implementation Decisions

The following are deliberately not fixed by this domain document:

- Exact WAL and journal technology.
- Custom WAL implementation.
- Consensus protocol such as Raft or Paxos.
- Replication protocol.
- Snapshot format and exact frequency.
- Journal segment size and cleanup thresholds.
- Order-book collection and memory layout.
- Exact retry and backpressure thresholds.
- Kafka topic and partition configuration.
- Matching outcome publication mechanism.
- Detailed operational correction authorization workflow.
- Advanced order types and auction behavior.

These will be addressed through implementation design, ADRs and benchmarking when appropriate.

---

## 19. Core Matching Invariants Summary

1. Price-time priority is enforced using authoritative ordering.
2. Client timestamps never determine priority.
3. Each instrument has one logical active matching owner.
4. Commands are processed in authoritative sequence.
5. Sequence gaps are never silently skipped.
6. Matching outcomes are durably committed before becoming final.
7. Matching operations producing multiple executions are atomic.
8. Duplicate commands cannot create duplicate executions.
9. Committed executions are immutable.
10. Journal recovery reproduces deterministic matching outcomes.
11. Snapshots represent consistent sequence boundaries.
12. Downstream delivery failure never rolls back committed matching outcomes.
13. Matching and execution delivery progress are tracked independently.
14. Backpressure prevents unsafe backlog growth.
15. Correctness takes priority over availability for a corrupted or inconsistent instrument partition.
16. Instrument configuration and matching rule versions remain available for historical replay.
17. Matching Engine exclusively owns matching decisions and order-book state.

---

## 20. Review and Change Management

This document defines the Matching Domain baseline.

Changes to matching invariants, sequencing semantics, execution finality, recovery guarantees or service ownership require explicit architectural review.

Implementation details may evolve without changing domain invariants, provided correctness and compatibility are preserved.

Cross-service consistency will be reviewed again as part of FT-03-06.


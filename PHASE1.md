# Phase 1 implementation tracker

Baseline `4aedade` on main. Reviewed the controller, service, models, repositories,
exception mapping, configuration, Maven build, container, CI, tests and k6 script.

| Work | Status | Evidence or next check |
| --- | --- | --- |
| Duplicate exclusion | Implemented | V2 primary key, TransferClaimRepository and matching-payload replay |
| Balance isolation | Implemented | AccountService locks both rows in ascending ID order before checking funds. @Version remains in place. |
| Ledger integrity | Implemented | One leg per key and type. Both legs and balances commit with the claim. The constraint alone cannot require both legs. |
| Request handling | Implemented | Typed account creation, money bounds, 400 validation, 409 key conflict, generic unexpected error |
| Regression suite | Pending execution | ConcurrentTransferTest, PaymentIntegrationTest and AccountServiceTest. Maven download unavailable locally, no Docker daemon. |
| Existing database upgrade | Pending rehearsal | Check legacy rows and retry behavior on a disposable restored copy |
| Performance | Unmeasured | No throughput, latency, availability or load claims. The original k6 script uses a single virtual user and fresh keys. |

## Why the order matters

Two servers can both see no ledger row. A version check at flush can reject one
writer after both have called the bank. Instead each request tries to insert first.
PostgreSQL arbitrates by primary key. At READ COMMITTED the loser can read the
committed payload in a new statement. If the owner rolls back, a waiter can win.
Different keys still compete for balances, so every transfer locks the lower account
ID first. This serializes hot accounts. Keep this tradeoff visible in any benchmark.

## Migration checklist

Stop old writers. The old configuration recreates tables at startup. Back up and
restore into an isolated database. Empty databases use V1 then V2 automatically.
For an existing Hibernate schema verify the V1 equivalent, then explicitly baseline
Flyway at version 1 on the copy before applying V2. Check that every legacy debit has
one equal credit with the old -CREDIT suffix. V2 rejects inconsistent pairs and
negative balances. Reconcile failures manually. Verify balances, pair counts and
replay of old keys before rollout. Never restart the old create-mode binary on migrated data.

## Open risks in priority order

1. Block deployment until authentication, account ownership checks and controlled funding
   replace caller-selected balances. Scope keys to authenticated clients before multi-tenant use.
2. The simulated bank runs inside the lock window. A real bank can succeed before a local
   rollback. Add a transactional outbox, provider idempotency, reconciliation and timeouts.
   The former circuit-breaker annotation was self-invoked and has been removed. No breaker guarantee.
3. Add rate limits, bounded lock waits, operational logging with redaction and dependency review.
   The Dockerfile runs as root. No production security certification or availability proof.
4. Measure a specified workload against a seeded database, reporting environment, duration,
   successful commits, errors and latency percentiles separately for new keys and retries.

## CI history

- [Run 9](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52511768489) compiled and passed five unit tests. Eight setup errors came from Docker API 1.32 versus minimum 1.40. Updated Testcontainers to 1.21.4.

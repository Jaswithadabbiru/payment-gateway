# Phase 1 implementation tracker

Historical snapshot. See [Phase 2](PHASE2.md) for current ownership rules, migration and test evidence.

Baseline `4aedade` on main. Reviewed the controller, service, models, repositories,
exception mapping, configuration, Maven build, container, CI, tests and k6 script.

| Work | Status | Evidence or next check |
| --- | --- | --- |
| Duplicate exclusion | Implemented and tested | V2 primary key, TransferClaimRepository and matching-payload replay |
| Balance isolation | Implemented and tested | AccountService locks both rows in ascending ID order before checking funds. @Version remains in place. |
| Ledger integrity | Implemented and tested | One leg per key and type. Both legs and balances commit with the claim. The constraint alone cannot require both legs. |
| Request handling | Implemented, partial test coverage | Typed account creation, money bounds, 400 validation, 409 key conflict, generic unexpected error |
| Regression suite | Passed on CI | 16 tests, 0 failures, 0 errors, 0 skipped. See run 10 below. |
| Existing database upgrade | Synthetic migration passed | Real database restore rehearsal still pending. Check historical keys and balances before deployment. |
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
- [Run 10](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52511981093) at `1589cf8` passed with Java 21 and PostgreSQL 15.20 via Testcontainers. Five Mockito tests, one HTTP integration test, seven transfer scenarios, one context startup and two migration tests. The external bank was mocked.

## Verified outcomes

| Scenario | Observed assertion |
| --- | --- |
| Eight concurrent identical requests and a retry with a different decimal scale | All HTTP 200, one bank invocation, one claim, one debit and one credit. Balances 100/50 became 75/75. |
| One key, competing amounts | One 200 and one 409. Balances match the winner. |
| Two withdrawals of 80 against 100 | One 200 and one 400. Final balances 20/130. |
| Opposite directions with keys K and K-CREDIT | Both succeeded. Final balances 80/70. |
| Bank rejection then retry | No committed changes after rejection. Retry succeeded. |
| Retry blocked behind a failed owner | PostgreSQL reported a blocked insert before owner release. HTTP 500 then 200, two mock bank calls and one committed pair. |
| Blank key or excessive precision | HTTP 400, no bank interaction or writes. |
| Legacy schema | Synthetic pair migrated, direct duplicate claim rejected and orphaned debit migration aborted. |

These checks cover selected interleavings on a single application instance. They do not
measure sustained traffic, multi-instance availability or external settlement.

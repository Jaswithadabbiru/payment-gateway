# Phase 5 implementation tracker

See [Phase 6](PHASE6.md) for authenticated end-to-end transfer workloads and settlement measurements.
[PR 5](https://github.com/Jaswithadabbiru/payment-gateway/pull/5) · [Changes since Phase 4](https://github.com/Jaswithadabbiru/payment-gateway/compare/7922a0f...phase-5/database-performance) · [Benchmark results](benchmarks/RESULTS.md)

## Decisions

| Work | Decision and practical effect | Verification |
| --- | --- | --- |
| Active holds | A partial index stores only pending and review requests with amounts and receiving IDs. For the fixture, the outstanding list contains 1,000 of 100,000 requests. | EXPLAIN selected open_transfer_holds. |
| Transfer ledger | Index account_id and descending id. Read 51 rows, return up to 50 and use the last returned ID as an exclusive cursor. A new deposit or transfer cannot shift an earlier row onto the next page by changing an offset. | Owner and nonowner HTTP tests, empty page, invalid cursor, 55 entries and another transfer between pages. |
| Reconciliation | The type check and unique constraint guarantee at most one leg of each type per claim. Join the debit and credit directly. Flag either missing leg, wrong amount or account, or unexpected postings on a non-success. | Compare V5 and V6 results on a deliberately inconsistent schema and run existing recovery tests. |
| Lock contention | Fetch both accounts in one query ordered by ID with FOR NO KEY UPDATE. Two customers paying each other still acquire locks in the same order. | Separate and shared-account lock trials, competing withdrawals, opposite-direction and duplicate request tests. |
| Transfer claims | INSERT RETURNING retrieves status and ID. On conflict, a fresh READ COMMITTED query checks the payload and returns status. No extra status fetch in the reservation transaction. | Replays, mismatched requests, timeout recovery and ownership tests. |
| HikariCP | Fixed pool with DB_POOL_SIZE per process. Keep the prior effective default of 10. Ten favored independent pairs, while four reduced p95 when all clients used account 1. | Pools of 4, 6 and 10, plus exhaustion, rollback and connection reuse checks. |
| Existing indexes | Retain dispatch_due and existing key, token and ownership indexes. Outbox polling already uses dispatch_due. | Polling control and SQL plans. |

## Operating notes

- Migration V6 builds two ordinary indexes and replaces a view. Back up first and rehearse on a restored copy. Schedule a maintenance window because index creation can block writes. Review the existing 10-second JDBC socket timeout before large builds. No live database was migrated.
- The view rewrite depends on valid_leg and one_leg_per_type. Revisit the query before changing those constraints. The full audit still inspects history. Run it outside the payment request path.
- Pool sizing must account for the total across replicas. For example, four instances at ten connections can occupy 40 database connections. Reserve headroom for migration, administration and other applications. Keep room for provider work and the durable outbox. Recheck the budget under production-like traffic.
- The application has a new authenticated GET /accounts/{id}/ledger route. No funding credits or pending holds are returned. It exposes posted entries for the authenticated account owner and follows ID order, not guaranteed commit order.
- No production database, external bank or real financial records were used. The measurements do not establish payment throughput, API latency, scalability or availability. Phase 6 should test those independently.

## Verification

- [Run 24](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52520634358) used unmodified Phase 4 production code. Pool order was fixed, so the first sizing impression was discarded.
- [Run 25](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52521018803) compared both schemas and rotated pool order. A ten-connection pool reduced independent-pair p95 compared with six. No evidence justified a universal reduction.
- [Run 26](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52521389827) passed 51 tests including the ledger cursor and pool exhaustion checks.
- [Run 27](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52521811273) passed 53 tests, zero failures, errors or skips, including the V5 vs V6 report equivalence and Hikari binding tests.

| Median SQL time | Run 26 before → after | Run 27 before → after |
| --- | --- | --- |
| Active sender holds | 8.897 → 0.196 ms | 10.495 → 0.209 ms |
| Transfer history SQL | 8.520 → 0.071 ms | 9.467 → 0.080 ms |
| Full exception count | 1068.937 → 917.362 ms | 1140.034 → 947.167 ms |
| Due work lookup | 0.047 → 0.047 ms | 0.068 → 0.049 ms |
| Rollback-only 2,000-leg insert | 60.772 → 67.323 ms | 69.253 → 76.840 ms |

At ten connections, one ordered query reduced independent-pair p95 from 7.2965 to 4.8275 ms in run 27. Shared-account p95 rose from 4.3655 to 4.7345 ms even as completed lock transactions per second increased. The pattern repeated across both runs. Keep monitoring shared accounts and the roughly 11% bulk insert cost. See the [full comparison](benchmarks/RESULTS.md) for all pool sizes, raw data and limitations.

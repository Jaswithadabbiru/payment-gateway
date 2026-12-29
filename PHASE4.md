# Phase 4 implementation tracker

[Phase 5](PHASE5.md) covers database pooling, indexes and reconciliation measurements.
[PR 4](https://github.com/Jaswithadabbiru/payment-gateway/pull/4) builds on Phase 3 at 6ba3050.
[Phase 4 changes only](https://github.com/Jaswithadabbiru/payment-gateway/compare/6ba3050...phase-4/provider-resilience).
The previous [payment states and reconciliation procedure](PHASE3.md) still apply.
No schema changes. Use the final Phase 3 schema before starting this branch.

## Decisions and examples

| Protection | Implementation | Customer impact |
| --- | --- | --- |
| Provider deadline | ProviderGuard waits up to 2 seconds for a combined lookup and submission attempt. On timeout it requests cancellation and keeps the hold. | A bank can commit a 10 INR payment and lose its reply. The next worker checks that same UUID before considering a new submission. |
| Bulkhead | Four dedicated provider threads per application, direct handoff and no waiting queue. A task that ignores interruption keeps its slot until it exits. | When all slots are busy, the next accepted payment stays in PostgreSQL for later processing. |
| Circuit breaker | Resilience4j tracks the latest 10 attempts. With at least 4 observations, a failure rate of 50% opens the breaker. The next call after 15 seconds can start the two-probe recovery window. | An unavailable bank stops receiving repeated calls for a while. A valid business decline is a healthy response. |
| Durable retries | PaymentWorker records the reason and next due time. The first four ordinary retry delays are randomized within 1–2, 2–4, 4–8 and 8–16 seconds. | After an outage, customers' payments become due at different times. Actual processing may be later due to polling or contention. |
| Lookup-only review | Invalid provider inputs or conflicting results enter REVIEW immediately. A reviewed payment never submits again, even if a later lookup reports ABSENT. | A mismatched recipient is investigated before any further money movement. A verified decision can still resolve the hold. |
| Request limits | A bounded Caffeine cache stores synchronized 60-second windows. The MVC interceptor rejects excess requests with HTTP 429 and Retry-After before controller work. | An overactive client cannot consume another customer's write budget. A customer can still check a pending transfer or sign out. |

## Configuration and scope

| Setting | Default | Meaning |
| --- | ---: | --- |
| payments.provider.workers | 4 | Maximum concurrent provider tasks in this JVM |
| payments.provider.timeout-ms | 2000 | Caller wait for the provider task, below the 30-second lease |
| payments.provider.open-ms | 15000 | Breaker cooldown before probing |
| payments.limits.credentials | 20 | Combined login and registration attempts per direct peer per minute |
| payments.limits.writes | 60 | Account creation, funding and transfers per customer per minute |
| payments.limits.reads | 180 | Account and payment reads per customer per minute |
| Hikari connection and validation timeouts | 3000 / 1000 ms | Pool acquisition and validation |
| PostgreSQL connectTimeout and socketTimeout | 3 / 10 s | JDBC connection and socket read limits for the application datasource |

These are settings, not measured response times or throughput. The provider wait does
not bound the complete HTTP request. JDBC timeouts also affect ordinary database work.
Review socket timeout settings before long migrations. No real bank HTTP client exists
yet. Configure its transport timeouts separately when integrating one.

## Outbox diagnosis

Inspect the existing Phase 3 report and recent nonterminal records on a trusted connection.

```sql
SELECT r.payment_id, r.status, o.attempts, o.last_error, o.due_at
FROM payment_outbox o JOIN transfer_requests r USING (payment_id)
ORDER BY o.due_at LIMIT 50;
```

- BUSY or CIRCUIT_OPEN means no provider call started. The lease is released and the
  attempt counter restored when this transaction commits. Check pending work and provider health.
- TIMEOUT, INTERRUPTED or TRANSIENT means the outcome may be unknown. Preserve the
  hold. A retry checks the original ID. Only a verified ABSENT allows resubmission
  within the five-attempt budget.
- INVALID or UNRESOLVED means lookup-only review. Compare provider and ledger records.
  A five-minute review interval is retained. Do not clear a hold merely because time passed.
- Attempts count dispatch attempts, including lookups. A process crash before lease
  completion can still consume an attempt. A timeout is not evidence of a failed debit.

## Limits and remaining work

- The breaker, thread pool and request counters are per instance. Restarts, cache eviction,
  multiple replicas and fixed-window boundaries affect quotas. Deploy shared controls at
  a trusted gateway before relying on cluster-wide quotas. A reverse proxy may group multiple
  callers under one direct peer address.
- The interceptor runs after bearer authentication. Invalid token traffic still reaches the
  security filter. It cannot replace network-level abuse controls. Logout is exempt.
- The simulator shares PostgreSQL with the ledger. Dedicated threads bound provider work,
  but a database outage still affects both. The scheduled sweep visits jobs sequentially.
  Review pool sizing, backlog behavior and lock waits under representative load.
- Tests cover controlled failures, not a real bank, multi-host outages or sustained load.
  No availability, P95 latency or TPS figures are claimed.

## CI evidence

- [Run 20](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52518746922) passed 42 tests, including breaker recovery, valid declines, stuck provider calls, bounded jitter and concurrent quota accounting.
- [Run 21](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52518992074) passed 47 tests, including timeout after a committed simulator decision, deferred attempts, immediate review and HTTP quotas.
- [Run 22](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52519237341) at 784c3e3 passed 49 tests with zero failures, errors or skips. The final two cases verify pool saturation followed by recovery and no resubmission after conflicting records. Java 21 and PostgreSQL Testcontainers.

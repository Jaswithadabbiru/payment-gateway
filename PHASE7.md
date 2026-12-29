# Phase 7 — Observability and bottleneck diagnosis

Status: PARTIAL; Prometheus registry dependency added, runtime exposure and tests not yet verified. No performance fix or new benchmark result is claimed.

## Baseline
Source: [Phase 6 tracker](PHASE6.md) and [benchmark report](benchmarks/load/RESULTS.md).

| Workload | Settled TPS | P99 settlement ms | Phase 7 result |
|---|---:|---:|---|
| 400/s for 60 seconds | 399.99 | 15 | Pending |
| 64 VUs | 508.13 | 2545 | Pending |
| 128 VUs | 390.43 | 5334 | Pending |
| 1000/s spike | 327.88 | 5153.56 | Pending |

At 128 VUs, sampled Hikari waiters peaked at 88. This is evidence of contention, not proof of the root cause.

## Implementation and validation
- [x] Add Micrometer Prometheus registry dependency (committed; build not yet verified).
- [ ] Secure metrics endpoint and test authorization.
- [ ] Instrument payment lifecycle, deferral causes, outbox age, provider and database waits.
- [ ] Add structured logs, correlation IDs, tracing, dashboards and alerts.
- [ ] Reproduce baseline, isolate bottlenecks, implement targeted fixes.
- [ ] Repeat comparable workloads and verify ledger invariants, balances and reconciliation.
- [ ] Publish raw evidence and before/after results; no estimated improvements.

Keep financial locking and idempotency intact. Avoid payment IDs, customer IDs and secrets in metric labels. Keep management endpoints private. Compare identical workload profiles and record runner configuration, dropped starts and client-observed settlement latency.

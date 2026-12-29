# Phase 6 implementation tracker

[Draft PR 6](https://github.com/Jaswithadabbiru/payment-gateway/pull/6) builds on [Phase 5](PHASE5.md). [Phase 6 changes only](https://github.com/Jaswithadabbiru/payment-gateway/compare/8c41bee...phase-6/end-to-end-load). [Performance tables](benchmarks/load/RESULTS.md).

## What was exercised

| Work | Evidence required before publishing a stage |
| --- | --- |
| End-to-end transfer | k6 sends authenticated INR 1 transfers over HTTP through Spring Security, reservation, the outbox, a separately committed bank simulator and PostgreSQL settlement. The scheduler is enabled. |
| Concurrent clients | One, four, 16, 64 and 128 virtual users execute one logical transfer per iteration. Closed-loop clients wait for settlement before starting again. |
| Contended receiver | The merchant case directs all 16 virtual users to one recipient. Compare with parallel, where senders have separate recipients. |
| Duplicate requests | Replay every fifth completed payment using the same key. Require the original payment ID and success, without another debit. Earlier tests cover simultaneous duplicates. |
| Quota | One account sends 65 requests. Require 60 settlements and exactly five HTTP 429 responses. The remaining tests rotate seeded identities under the same limits. |
| Offered load and spike | Schedule 50, 100, 200 and 400 starts per second for 12 seconds each with a 64-VU cap. Offer 1,000 per second for six seconds with a 128-VU cap. Record unstarted iterations separately. |
| Recovery and sustained traffic | Recheck four clients after the spike, then offer 100 starts per second for 60 seconds. Fresh stage customers and post-stage checks introduce pauses. This is not a continuous soak or a failover test. |
| Pool pressure | Sample Hikari active and waiting counts every 50 ms during each process. Sample peaks are lower bounds, not a full trace. |
| Integrity | Match per-stage unique successes to the database increase. Require one accepted provider record and two ledger entries per successful payment, correct per-account balances, no negative balances, no holds, no remaining outbox work and an empty reconciliation report. |

## How to interpret the numbers

- Settled TPS equals verified unique settlements divided by the k6 elapsed test duration, including time for in-flight iterations to finish. Warmup, quota checks, rejected requests, repeated POSTs and GET polls do not count as additional payments.
- Settlement latency runs from the original POST until the client observes SUCCEEDED. After HTTP 202 it includes polling every 100 ms for the first two seconds and every 250 ms thereafter. It therefore measures customer-visible waiting. Timing uses the client clock at millisecond resolution. Trend percentiles can interpolate.
- POST latency measures only the first successful or pending HTTP response. k6 excludes connection establishment from request duration. A fast 202 can precede a long wait for the money.
- A dropped iteration is a scheduled start k6 could not issue. The application never received it. Inspect both dropped counts and completion latency before calling a rate sustainable.
- Data preparation, test-token issuance and post-run audits occur outside the measured windows. Every request still passes the normal token and ownership checks. Registration, login, funding and a live banking network are outside this workload.
- Each stage starts a fresh k6 process. The application and database persist across stages. Java, PostgreSQL and k6 share a runner. Hardware, warmup, growing history and generator capacity affect these observations. No cluster, external bank, TLS or public network is exercised.

## Reproduction and boundaries

See [README](README.md) for the Maven command. The harness uses a local test database and scripted fixtures. No production secrets are required. The Java harness runs the k6 container on the host network to reach only the loopback server. Run on an isolated Linux development or CI host. Keep the generated credential input private. Only sanitized aggregate lines belong in the benchmark archive.

The results establish behavior for the exercised scenarios only. Separate load generation, longer endurance tests, multiple replicas and explicit service-level targets are needed for production capacity claims.

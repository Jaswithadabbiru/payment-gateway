# PostgreSQL benchmark evidence

[Run 26](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52521389827) and [Run 27](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52521811273) are two executions of the final benchmark. [Raw run 26](run-26.txt) and [raw run 27](run-27.txt) preserve the DB5 lines from the build logs.

## Method

Java 21, PostgreSQL 15.20 in a disposable Testcontainer on a GitHub-hosted Ubuntu runner.
Each run seeds V5 with 2,000 accounts, one owner, 100,000 requests, 198,000 ledger legs
and 1,000 pending outbox rows. It measures V5, applies V6 on the same instance and repeats.
Historical successes have no bank records. Pending senders are concentrated in 20 accounts.
The fixture is synthetic. Warm caches, host load, fixed schema order and data distribution affect the results.

- Timings are PostgreSQL execution medians from EXPLAIN ANALYZE with buffers, per-node timing off, JIT off and parallel query off. Two warmups per statement. Nine measured reads, five audits and seven writes. Blocks are shared hits plus reads on the last sample, not unique pages or physical disk reads.
- Holds groups active amounts by sender. History selects 51 entries for account 42 below ID 180000. The same SQL ran on both schemas. V5 had no corresponding HTTP history endpoint.
- Audit counts the complete exception view. Poll selects 32 due IDs using the existing index. Its tiny timing variations are a control. Both plans touched six blocks. The audit went from 4,152 temporary blocks written to zero on this fixture.
- Insert writes 2,000 ledger entries inside a transaction rolled back after each sample. It includes index maintenance and excludes commit. The two V6 indexes measured 57,344 and 7,225,344 bytes after these trials. These are main relation sizes on this fixture.
- Pool trials compare two separate locked reads and one ordered pair query against the same V6 accounts table, which V6 did not alter. Each transaction borrows a Hikari connection, locks both rows, commits and returns the connection. No provider, HTTP, balance updates or ledger writes. These rates cannot be reported as gateway TPS.
- Six measured rounds per combination after two warmups. Pool order rotates and query order alternates. Each round runs 16 synchronized clients with 50 transactions each. Independent clients use distinct pairs. Shared clients all lock account 1 first. Each column is the median of six round-level results. Borrow time includes pool acquisition. Total latency spans acquisition through return. Percentiles are per round, not pooled.
- No timing is a correctness threshold. The one-connection exhaustion test also checks timeout, implicit rollback, restored auto-commit and reuse.

## Reproduce

From the project root with Java 21, Docker and Python 3 available, use the following commands.

```sh
sh mvnw -Dtest=DatabaseBenchmarkTest test > /tmp/gateway-db.txt
python3 benchmarks/summarize.py /tmp/gateway-db.txt
python3 benchmarks/summarize.py benchmarks/run-26.txt benchmarks/run-27.txt
```

## Measurements

### run-26

| SQL | V5 ms | V6 ms | Elapsed change | V5 blocks | V6 blocks |
|---|---:|---:|---:|---:|---:|
| holds | 8.897 | 0.196 | -97.8% | 1334 | 7 |
| history | 8.520 | 0.071 | -99.2% | 1592 | 31 |
| audit | 1068.937 | 917.362 | -14.2% | 7424 | 5478 |
| poll | 0.047 | 0.047 | +0.0% | 6 | 6 |
| insert | 60.772 | 67.323 | +10.8% | 14082 | 20086 |

| Accounts | Pool | Queries | Lock transactions/s | p50 ms | p95 ms | Borrow p95 ms |
|---|---:|---:|---:|---:|---:|---:|
| Independent | 4 | 2 | 5144.2 | 0.7900 | 12.4030 | 11.6600 |
| Independent | 4 | 1 | 7816.8 | 0.5255 | 8.1280 | 7.6135 |
| Independent | 6 | 2 | 6135.2 | 1.0075 | 8.7755 | 7.7540 |
| Independent | 6 | 1 | 9145.0 | 0.6820 | 6.2485 | 5.5530 |
| Independent | 10 | 2 | 6805.6 | 1.5100 | 5.9435 | 4.4775 |
| Independent | 10 | 1 | 10019.1 | 0.9965 | 4.3830 | 3.3545 |
| Shared | 4 | 2 | 2732.9 | 1.4580 | 1.5580 | 0.0190 |
| Shared | 4 | 1 | 4857.4 | 0.7700 | 1.9410 | 0.0180 |
| Shared | 6 | 2 | 2741.9 | 2.1785 | 2.4025 | 0.0195 |
| Shared | 6 | 1 | 4814.8 | 1.2195 | 2.8815 | 0.0210 |
| Shared | 10 | 2 | 2697.4 | 3.6900 | 4.3130 | 0.0195 |
| Shared | 10 | 1 | 4825.1 | 1.7765 | 4.5875 | 0.0170 |

### run-27

| SQL | V5 ms | V6 ms | Elapsed change | V5 blocks | V6 blocks |
|---|---:|---:|---:|---:|---:|
| holds | 10.495 | 0.209 | -98.0% | 1334 | 7 |
| history | 9.467 | 0.080 | -99.2% | 1592 | 31 |
| audit | 1140.034 | 947.167 | -16.9% | 7424 | 5478 |
| poll | 0.068 | 0.049 | -27.9% | 6 | 6 |
| insert | 69.253 | 76.840 | +11.0% | 14082 | 20086 |

| Accounts | Pool | Queries | Lock transactions/s | p50 ms | p95 ms | Borrow p95 ms |
|---|---:|---:|---:|---:|---:|---:|
| Independent | 4 | 2 | 4491.6 | 0.9230 | 14.1310 | 13.3400 |
| Independent | 4 | 1 | 6804.6 | 0.6215 | 9.6465 | 8.9705 |
| Independent | 6 | 2 | 5490.0 | 1.1350 | 10.2790 | 9.0815 |
| Independent | 6 | 1 | 8264.6 | 0.7770 | 6.8640 | 6.1310 |
| Independent | 10 | 2 | 5784.9 | 1.7200 | 7.2965 | 5.5915 |
| Independent | 10 | 1 | 8654.8 | 1.1385 | 4.8275 | 3.6770 |
| Shared | 4 | 2 | 2423.8 | 1.6390 | 1.8225 | 0.0200 |
| Shared | 4 | 1 | 4253.1 | 0.9135 | 2.1315 | 0.0195 |
| Shared | 6 | 2 | 2423.2 | 2.4690 | 2.8145 | 0.0210 |
| Shared | 6 | 1 | 4319.9 | 1.3315 | 3.0475 | 0.0180 |
| Shared | 10 | 2 | 2459.8 | 4.0865 | 4.3655 | 0.0190 |
| Shared | 10 | 1 | 4351.6 | 2.1785 | 4.7345 | 0.0180 |

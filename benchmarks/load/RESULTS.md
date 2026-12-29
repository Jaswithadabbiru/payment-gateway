# Phase 6 transfer benchmark

**399.99 settled TPS** over a 60.004-second test at 400 scheduled starts/s. The client observed P50 of 4 ms, P95 of 6 ms and P99 of 15 ms. No iterations dropped at this rate. This is the highest one-minute target tested. It is not a production capacity limit.

[Method, trade-offs and integrity checks](../../PHASE6.md) · [k6 scenario](../../load-test.js) · [PostgreSQL assertions](../../src/test/java/com/jaswitha/payment_gateway/PaymentLoadTest.java)

Both GitHub-hosted runners reported 4 JVM processors, a Hikari pool of 10, Java 21, PostgreSQL 15.20 and grafana/k6:0.54.0. One application instance, a local bank simulator, k6 and PostgreSQL shared each runner. Keep the two runs separate. Their fixtures, stage order and warmup differ. The tables below use the verified records only.

## Capacity follow-up

[Run 31](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52525672668) · [Raw verified records](run-31.txt)

### Client-observed settlement

All latency figures are milliseconds. Wall time includes the final in-flight iterations. Dropped iterations never reached the gateway. VUs are a ceiling in arrival-rate stages.

| Stage | VUs | Target/s | Wall s | Settled | Dropped | TPS | P50 | P95 | P99 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 4 | – | 10.009 | 4177 | 0 | 417.34 | 8.00 | 17.00 | 22.00 |
| hold200 | 64 | 200 | 60.004 | 12001 | 0 | 200.00 | 3.00 | 5.00 | 11.00 |
| hold400 | 64 | 400 | 60.004 | 24001 | 0 | 399.99 | 4.00 | 6.00 | 15.00 |
| rate600 | 64 | 600 | 14.711 | 7170 | 31 | 487.38 | 7.00 | 32.00 | 1957.24 |
| rate800 | 64 | 800 | 14.259 | 8301 | 1300 | 582.15 | 16.00 | 32.00 | 2512.00 |

### First transfer POST only

k6 request duration for HTTP 200 and 202 responses excludes connection setup, subsequent polls and replays. The last two columns are sampled maxima during the k6 process.

| Stage | P50 ms | P95 ms | P99 ms | 202 | Polls | Replays | Active connections | Waiting threads |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 8.16 | 16.82 | 22.19 | 0 | 0 | 0 | 4 | 0 |
| hold200 | 3.30 | 4.40 | 11.28 | 0 | 0 | 0 | 5 | 0 |
| hold400 | 3.77 | 6.23 | 14.78 | 6 | 105 | 0 | 9 | 2 |
| rate600 | 6.60 | 29.13 | 49.36 | 125 | 2432 | 0 | 10 | 30 |
| rate800 | 15.30 | 26.41 | 35.69 | 267 | 5565 | 0 | 10 | 19 |

The measured stages settled 55,650 unique transfers. Including warmup and quota checks, PostgreSQL recorded 56,754 settlements and 113,508 ledger entries. Five quota requests returned 429. No other HTTP failures or outstanding payments remained.

## Scenario sweep

[Run 30](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52524494571) · [Raw verified records](run-30.txt)

### Client-observed settlement

All latency figures are milliseconds. Wall time includes the final in-flight iterations. Dropped iterations never reached the gateway. VUs are a ceiling in arrival-rate stages.

| Stage | VUs | Target/s | Wall s | Settled | Dropped | TPS | P50 | P95 | P99 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| single | 1 | – | 10.003 | 1718 | 0 | 171.74 | 5.00 | 8.00 | 12.00 |
| independent | 4 | – | 12.003 | 5722 | 0 | 476.70 | 8.00 | 12.00 | 16.00 |
| parallel | 16 | – | 13.894 | 6849 | 0 | 492.95 | 11.00 | 24.00 | 45.52 |
| merchant | 16 | – | 13.642 | 4876 | 0 | 357.43 | 33.00 | 51.00 | 63.00 |
| retry | 16 | – | 13.484 | 8006 | 0 | 593.74 | 12.00 | 18.00 | 27.00 |
| stress64 | 64 | – | 14.467 | 7351 | 0 | 508.13 | 15.00 | 39.00 | 2545.00 |
| stress128 | 128 | – | 16.144 | 6303 | 0 | 390.43 | 20.00 | 3577.80 | 5334.00 |
| rate50 | 64 | 50 | 12.007 | 601 | 0 | 50.05 | 5.00 | 6.00 | 7.00 |
| rate100 | 64 | 100 | 12.001 | 1200 | 0 | 99.99 | 4.00 | 6.00 | 6.01 |
| rate200 | 64 | 200 | 12.001 | 2400 | 0 | 199.98 | 4.00 | 5.00 | 6.00 |
| rate400 | 64 | 400 | 12.004 | 4801 | 0 | 399.93 | 4.00 | 9.00 | 14.00 |
| spike | 128 | 1000 | 9.836 | 3225 | 2776 | 327.88 | 20.00 | 3579.80 | 5153.56 |
| recovery | 4 | – | 12.005 | 7097 | 0 | 591.17 | 7.00 | 9.00 | 11.00 |
| sustained | 64 | 100 | 60.005 | 6001 | 0 | 100.01 | 4.00 | 5.00 | 6.00 |

### First transfer POST only

k6 request duration for HTTP 200 and 202 responses excludes connection setup, subsequent polls and replays. The last two columns are sampled maxima during the k6 process.

| Stage | P50 ms | P95 ms | P99 ms | 202 | Polls | Replays | Active connections | Waiting threads |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| single | 5.27 | 8.18 | 11.96 | 0 | 0 | 0 | 1 | 0 |
| independent | 7.57 | 11.76 | 16.43 | 0 | 0 | 0 | 4 | 0 |
| parallel | 10.99 | 23.35 | 33.36 | 55 | 1033 | 0 | 10 | 6 |
| merchant | 33.33 | 50.25 | 59.79 | 15 | 264 | 0 | 10 | 5 |
| retry | 11.38 | 17.96 | 23.56 | 45 | 859 | 1602 | 10 | 5 |
| stress64 | 15.07 | 30.48 | 43.53 | 283 | 5943 | 0 | 10 | 33 |
| stress128 | 19.10 | 38.27 | 110.63 | 362 | 10576 | 0 | 10 | 88 |
| rate50 | 5.07 | 5.63 | 6.04 | 0 | 0 | 0 | 1 | 0 |
| rate100 | 4.30 | 5.26 | 6.11 | 0 | 0 | 0 | 1 | 0 |
| rate200 | 3.80 | 4.57 | 5.82 | 0 | 0 | 0 | 2 | 0 |
| rate400 | 4.30 | 8.51 | 13.49 | 0 | 0 | 0 | 5 | 0 |
| spike | 19.15 | 45.15 | 75.46 | 215 | 5943 | 0 | 10 | 50 |
| recovery | 6.41 | 8.43 | 10.53 | 0 | 0 | 0 | 4 | 0 |
| sustained | 3.92 | 4.74 | 5.76 | 0 | 0 | 0 | 1 | 0 |

The measured stages settled 66,150 unique transfers. Including warmup and quota checks, PostgreSQL recorded 67,091 settlements and 134,182 ledger entries. Five quota requests returned 429. No other HTTP failures or outstanding payments remained.

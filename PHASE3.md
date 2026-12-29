# Phase 3 implementation tracker

See [Phase 4](PHASE4.md) for revised retry timing, review classification and overload handling.
Built on [Phase 2](PHASE2.md) at feaf4eb. [Phase 3 changes](https://github.com/Jaswithadabbiru/payment-gateway/compare/feaf4eb...phase-3/payment-lifecycle) · [API and local setup](README.md).
The bank is simulated. No customer data, real deposits or external settlement are involved.

## Payment lifecycle

| State | POST result | Example with 100 INR and a 25 INR transfer |
| --- | --- | --- |
| PENDING | 202 | Posted balance remains 100, spendable balance falls to 75, recipient has no credit yet. |
| SUCCEEDED | 200 | The bank confirmed. The sender now has 75 and the recipient gained 25. The debit and credit commit together. |
| DECLINED | 422 | A definite refusal releases the hold. The sender can spend all 100 again. This key stays declined. |
| REVIEW | 202 | The bank has not given a reliable decision. Keep the 25 held while checking the original payment ID. |

Poll GET /accounts/payments/{id} with the sender owner's token. If the POST response
was lost, retry the same body and key. A fresh key would authorize a new payment.
Only after a definitive decline should a customer initiate another attempt with a new key.

## Decisions and checks

| Work | Implementation and practical consequence | Evidence |
| --- | --- | --- |
| Controlled funding | A trusted operator imports a verified receipt. Its UUID fixes the amount, currency and recipient. An owner redeeming it twice gets one credit. | ReceiptImportTest and SecurityIntegrationTest |
| Atomic reservation | The claim, hold, recipient capacity reservation and outbox row commit together. A pending withdrawal of 80 against 100 blocks another withdrawal of 30. | ConcurrentTransferTest and LifecycleIntegrationTest |
| Dispatch | The HTTP request attempts immediate dispatch after commit. A scheduled sweep also picks up due work. Closing the app after reservation cannot erase the work. | ScheduledRecoveryTest |
| Worker coordination | An atomic lease lets one worker handle a job. A new lease invalidates old responses. A delayed rejection cannot reverse a newer settlement. | ConcurrentTransferTest and LifecycleIntegrationTest |
| Provider identity | Each retry uses the same server-issued UUID. If the bank processed a payment but the reply was lost, lookup recovers its decision. Mismatched details return UNKNOWN. | ExternalBankService and LifecycleIntegrationTest |
| Local settlement | A transaction locks both accounts by ascending ID, releases holds, applies the decision, writes successful ledger legs and removes work. A credit write failure rolls everything in that transaction back. | Forced credit constraint failure followed by recovery |
| Reconciliation | The worker checks outstanding decisions. The payment_exceptions view reports anomalies in completed and pending work separately. Operators can investigate without automatically rewriting history. | Reconciliation drift test |
| Security | The client cannot dictate a deposit amount or read another customer's status. Receipt currency and owner must match. | SecurityIntegrationTest |
| Migration | V4 marks earlier committed claims historical and successful. V5 checks historical ledger pairs without requiring simulator records for them. | PaymentGatewayApplicationTests |

## Recovery policy and limitations

- The scheduler runs with a one-second fixed delay and scans up to 32 due jobs. A lease lasts 30 seconds. If the process stops, the next worker can take over after expiry. These are configuration choices, not performance measurements.
- On a normal unconfirmed response, wait 2, 4, 8 and 16 seconds across attempts. Starting at attempt five, unresolved jobs enter REVIEW and are checked every five minutes. Only an explicit ABSENT permits another submission within the attempt budget. Exceptions during local settlement leave the lease for recovery. Failed leases also consume attempts.
- A payment can remain on hold indefinitely if the provider never confirms it. Inspect the provider record and escalate. Never release funds solely because a timer expired. No manual override API is provided.
- Polling the outbox provides at-least-once dispatch opportunities. Local settlement is transactional. Real settlement requires a provider that supports stable idempotency keys and authoritative lookup. The simulator uses a separate transaction in the same database. This does not exercise network partitions, real bank APIs or host-level failure.
- SQL receipt import trusts the operator's independent settlement verification. Restrict import permissions and use a stable upstream reference. Separate database roles, automated signed provider ingestion and accounting for an external clearing account remain future work.
- No throughput, availability, latency or recovery-time claims. The dispatch path still needs bounded remote calls, operational alerts and load testing before public deployment.

## Operator checklist

1. Stop previous writers, back up and test on a disposable restore. Use the [Phase 1](PHASE1.md) and [Phase 2](PHASE2.md) migration instructions first. Use final migrations from this branch on a clean V3 baseline. Earlier draft V4 checksums changed during development. Recreate disposable test databases from V3 if needed. Never reset a live database.
2. Verify previous payments were not enqueued. Compare balances and ledger counts before enabling writers. Never run Phase 2 binaries against pending Phase 3 holds.
3. Run the following read-only query. Investigate each exception against the original provider record, ledger, holds and outbox. Stale pending means older than five minutes. An empty report does not establish an independent bank balance match.

```sql
SELECT payment_id, account_id, reason
FROM payment_exceptions
ORDER BY reason, account_id;
```

4. After an outage, restart normal processing and monitor the report. A confirmed provider result allows the next lookup to settle or release. A missing outbox row, altered ledger or conflicting provider evidence needs human investigation.

## CI evidence

- [Run 15](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52516316123) passed 23 adapted tests. The former immediate bank-failure rollback expectation was replaced with a pending hold and lookup recovery.
- [Run 16](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52516537042) passed 32 tests including concurrent receipt redemption and crash-state recovery.
- [Run 17](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52516778309) passed 36 tests including the psql importer, scheduled recovery, stale worker and interrupted settlement.
- [Run 18](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52517009546) at 05cfbe2 passed 37 tests with zero failures, errors or skips. The read-only report detected injected hold, ledger and provider drift. CI used Java 21 and PostgreSQL Testcontainers.

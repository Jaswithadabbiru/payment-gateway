# Phase 2 implementation tracker

Historical snapshot. See [Phase 3](PHASE3.md) for controlled funding, holds and current settlement behavior.
Based on Phase 1 at 52c2414. This branch contains the earlier work because PR #1 was still open.
Compare the [Phase 2 changes only](https://github.com/Jaswithadabbiru/payment-gateway/compare/52c2414...phase-2/account-security).
See [README](README.md) for API usage and [Phase 1](PHASE1.md) for the original concurrency design.

## Decisions and evidence

| Decision | Practical example | Coverage |
| --- | --- | --- |
| Register a customer with a unique normalized username and salted PBKDF2-HMAC-SHA256 password hash, 600,000 iterations | Alice and ALICE cannot register as two customers. The database stores a verifier. | Registration, duplicate, invalid password, login failures |
| Use Spring Security bearer authentication and a random 32-byte opaque token | A user signs out on a shared computer. Deleting the presented token digest invalidates it on subsequent requests. Other sessions remain independent. | Login, no-store response, missing and invalid token, logout, expiry, disabled customer |
| Store only SHA-256 token digests, check expiry and enabled status on each request | A 15-minute pass can be revoked early. Each request pays for a database lookup. | TokenStore and HTTP tests |
| Deny routes unless explicitly allowed. No cookie or Basic login | A customer can access their own account but cannot inspect operational endpoints. Revisit CSRF before introducing ambient browser credentials. | Denied actuator access and missing credentials |
| Derive identity from authentication in the service and return a restricted account view | Alice can pay Bob without seeing his balance. A foreign account and a missing account both return 404 on lookup. | Own and foreign reads, rejected foreign debit, successful peer transfer |
| Start at zero and reject extra JSON properties | A caller cannot choose an opening balance, a different owner or an admin role. | Request field rejection and account creation |
| Check the sender before replay, verify again under lock and enforce the sender/owner pair with a foreign key | A copied receipt cannot authorize a payment. A mistaken database insert with the wrong owner fails. | Cross-customer replay and direct SQL rejection |
| Scope both claims and ledger uniqueness by authenticated customer | Two shops may both call their first order order-1. Each gets one independent transfer. | Same-key peer transfers plus all seven authenticated concurrency scenarios |
| Freeze unverified legacy accounts | Two customers can share a display name. Matching names cannot establish ownership. | Migrated legacy key, blocked read, incoming and outgoing transfers |

## CI evidence

- [Run 12](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52514372386) at 6c1d83d passed 22 tests with Java 21 and PostgreSQL 15.20. Zero failures, errors or skipped tests.
- [Run 13](https://github.com/Jaswithadabbiru/payment-gateway/actions/runs/52514639401) at 590a436 passed 23 tests, including the new sender ownership foreign-key test. Seven security tests, seven concurrency scenarios, five service tests, three startup and migration tests and one HTTP integration test. Zero failures, errors or skips.
- Performance remains unmeasured. Tests use a mocked bank and disposable PostgreSQL. No load test, external security assessment or real payment was performed.

## Migration and deployment gates

1. Stop old writers, back up and restore to a disposable copy. Follow the Phase 1 baseline instructions first. V3 requires every historical sender to exist. Resolve orphaned senders before rollout.
2. V3 assigns existing accounts, claims and ledger entries to disabled identity 0. No customer can register as this identity. The application offers no reassignment API. Leave records frozen until verified ownership and a reviewed migration are available.
3. Any future ownership migration must move the account, its historical sender claims and both ledger legs consistently, preserving replay behavior and resolving key collisions. The foreign keys are immediate. A standalone account update is unsafe and may fail. Validate on a restored copy before scheduling a cutover.
4. No live data was touched. No funding API exists. Funded balances are test fixtures only. Before supporting real funds, implement controlled funding, a verified customer onboarding process and external settlement reconciliation.

## Remaining security work

- Require TLS at deployment, redact authorization and credential data from logs, review dependencies, add login and registration rate limits, and monitor failed access. Registration currently reveals username availability.
- Add expired-token cleanup, session management across devices, recovery, stronger authentication for sensitive operations and audit events. Logout cannot cancel a transfer already authorized in flight.
- A customer may send to a valid recipient ID. Recipient discovery and confirmation require further privacy review. No admin role or ownership overrides are exposed.
- The bank simulation remains inside a database transaction. Provider-side idempotency, an outbox and reconciliation remain open.

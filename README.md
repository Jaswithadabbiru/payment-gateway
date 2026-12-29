[![Java CI with Maven](https://github.com/Jaswithadabbiru/payment-gateway/actions/workflows/maven.yml/badge.svg)](https://github.com/Jaswithadabbiru/payment-gateway/actions/workflows/maven.yml)
# Payment Gateway

Java 21 / Spring Boot 3 demo of local account transfers on PostgreSQL.
The bank is a durable local simulator, which accepts new orders by default. Local development only. Do not expose this demo publicly or use real funds.

## Run

Use a fresh PostgreSQL 15 database named `kinexys` on localhost, port 5432.
Set `DB_USERNAME` and `DB_PASSWORD` and run `sh mvnw spring-boot:run`.
Flyway creates the schema and Hibernate validates it. For existing data read
[the Phase 1 checklist](PHASE1.md) and [Phase 2 migration notes](PHASE2.md) first.

Run `sh mvnw clean test` with a working Docker daemon. Tests use PostgreSQL via Testcontainers.
On Windows use `mvnw.cmd`. GitHub Actions runs on main pushes and pull requests targeting main.

## Customer API

Send JSON with Content-Type application/json. Use HTTPS outside loopback.
Never commit passwords or access tokens.

| Method and route | Input | Success |
| --- | --- | --- |
| POST /auth/register | username and password | 201 |
| POST /auth/login | username and password | 200 with accessToken |
| POST /accounts | name and currency, e.g. INR | 201 with zero balance |
| GET /accounts/{id} | No body | 200 for the owner |
| POST /accounts/funding | reference UUID | 200 on verified receipt redemption |
| POST /accounts/transfer | See below | 200 settled or 202 awaiting decision |
| GET /accounts/payments/{id} | Payment UUID | 200 for the sender's owner |
| POST /auth/logout | No body | 204 revokes the presented token |

Registration and login are public. All other routes above require
`Authorization: Bearer <accessToken>`. Log in again after 15 minutes.
Use 3–64 ASCII letters, digits, dots, underscores or hyphens for a username
(case insensitive). Passwords require 15 or more code points and at most 128 UTF-16 units.
Do not send roles, owner IDs or opening balances. Unknown fields are rejected.

## Transfer

POST JSON to `/accounts/transfer` with existing account IDs.

```json
{"fromAccountId":1,"toAccountId":2,"amount":10.00,"idempotencyKey":"order-391"}
```

The response contains paymentId and status. SUCCEEDED returns 200, PENDING and REVIEW
return 202, and DECLINED returns 422. Poll the status route or retry the identical
request after a timeout. Reusing a committed key with different owned accounts
or amount returns 409. Keys are scoped to one customer, case-sensitive and retained
even on decline. Money accepts up to 15 integer and 4 fractional digits.
The account view shows posted balance and available funds after holds.

## Funding and recovery

On a disposable local database, a trusted operator imports an independently verified
settlement once, using its stable UUID. Example for a test INR account with ID 1:

```sh
psql -d kinexys -v reference=393cb80f-437d-49b6-aad0-4a18833fb362 -v account_id=1 -v amount=100.00 -v currency=INR -f ops/import_verified_receipt.sql
```

The owner redeems it with POST /accounts/funding and JSON
`{"reference":"393cb80f-437d-49b6-aad0-4a18833fb362"}`.
Only the importer determines the amount and destination. Receipt verification
is external to this demo. Never grant customers SQL access.

See [Phase 3 tracker](PHASE3.md) for migration, recovery and reconciliation.
The Phase 6 load harness generates disposable authenticated accounts. No personal tokens are needed.

## Phase 4 resilience

See the [resilience tracker and failure examples](PHASE4.md) for provider limits,
circuit breaking and retry behavior. The provider is still a local simulator.
A 202 response means the payment remains unresolved. Keep the original key and
poll the payment status. For HTTP 429, wait for Retry-After before retrying the
same request. Logout remains accessible. Limits are local to each instance.

Configuration is in src/main/resources/application.yaml. The k6 quota check verifies that excess requests are rejected before settlement.

## Database performance and transfer history

See [Phase 5 measurements and implementation tracker](PHASE5.md) for the full
benchmark recipe, trade-offs and release checklist. Set DB_POOL_SIZE per JVM
(default 10). Budget connections across all replicas and other database clients.

Authenticated owners can fetch GET /accounts/{id}/ledger. This returns up to
50 posted transfer entries in descending ledger ID order. Pass the returned
nextBefore value as ?before=... for the next page and stop when it is null.
This view covers transfer debits and credits only. It excludes funding receipts,
pending holds and declined payments. Pages are independent reads, not a frozen
snapshot. Refresh from the first page to see recent commits.

## End-to-end load and stress tests

See [Phase 6](PHASE6.md) for test conditions and [measured results](benchmarks/load/RESULTS.md).
Run on Linux with Java 21, Docker Engine, Docker CLI and host networking. The
test starts a loopback Spring Boot server and an isolated PostgreSQL Testcontainer.
The k6 script is a template populated by PaymentLoadTest over standard input.
Do not run it directly or supply production credentials. Regular tests run a short
smoke profile. Run the complete scenario sweep and the additional fixed-rate
capacity profile separately with the following commands.

```sh
sh mvnw -Dtest=PaymentLoadTest -Dpayments.load.full=true test > /tmp/gateway-load.log
python3 benchmarks/load/summarize.py /tmp/gateway-load.log
sh mvnw -Dtest=PaymentLoadTest -Dpayments.load.capacity=true test > /tmp/gateway-capacity.log
python3 benchmarks/load/summarize.py /tmp/gateway-capacity.log
```

Check that Maven completed successfully before publishing figures. The summarizer
rejects missing stages, mismatched counts or missing final verification. Use a
fresh runner and repeat full trials before changing production limits.

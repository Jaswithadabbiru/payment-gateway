[![Java CI with Maven](https://github.com/Jaswithadabbiru/payment-gateway/actions/workflows/maven.yml/badge.svg)](https://github.com/Jaswithadabbiru/payment-gateway/actions/workflows/maven.yml)
# Payment Gateway

Java 21 / Spring Boot 3 demo of local account transfers on PostgreSQL.
The bank is a random failure simulator. Local development only. Do not expose this demo publicly or use real funds.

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
| POST /accounts/transfer | See below | 200 |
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

A successful retry returns the same HTTP 200 text. Reusing a committed key with
different account IDs or amount returns 409. Keys are scoped to the authenticated customer, case-sensitive and
retained indefinitely. Only successful transfers consume a key. Use the same key
after an ambiguous timeout. Money accepts up to 15 integer and 4 fractional digits.

Only the sender's owner can initiate a payment. Receiving funds does not grant
access to the sender's details. There is no public funding endpoint. Tests create
funded fixtures in an isolated database. For the k6 smoke script, provide
ACCESS_TOKEN, FROM_ID and TO_ID for a disposable local fixture only.

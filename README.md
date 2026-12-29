[![Java CI with Maven](https://github.com/Jaswithadabbiru/payment-gateway/actions/workflows/maven.yml/badge.svg)](https://github.com/Jaswithadabbiru/payment-gateway/actions/workflows/maven.yml)
# Payment Gateway

Java 21 / Spring Boot 3 demo of local account transfers on PostgreSQL.
The bank is a random failure simulator. Do not expose these unauthenticated APIs or use real funds.

## Run

Use a fresh PostgreSQL 15 database named `kinexys` on localhost, port 5432.
Set `DB_USERNAME` and `DB_PASSWORD` and run `sh mvnw spring-boot:run`.
Flyway creates the schema and Hibernate validates it. For existing data read
[the migration checklist and Phase 1 tracker](PHASE1.md) first.

Run `sh mvnw clean test` with a working Docker daemon. Tests use PostgreSQL via Testcontainers.
On Windows use `mvnw.cmd`. GitHub Actions runs on main pushes and pull requests targeting main.

## Transfer

POST JSON to `/accounts/transfer` with existing account IDs.

```json
{"fromAccountId":1,"toAccountId":2,"amount":10.00,"idempotencyKey":"order-391"}
```

A successful retry returns the same HTTP 200 text. Reusing a committed key with
different account IDs or amount returns 409. Keys are global, case-sensitive and
retained indefinitely. Only successful transfers consume a key. Use the same key
after an ambiguous timeout. Money accepts up to 15 integer and 4 fractional digits.

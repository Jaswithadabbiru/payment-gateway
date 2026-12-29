package com.jaswitha.payment_gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jaswitha.payment_gateway.security.TokenStore;
import com.jaswitha.payment_gateway.service.ExternalBankService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SecurityIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired TokenStore tokens;
    @Autowired ObjectMapper json;
    @MockBean ExternalBankService bank;
    private final HttpClient client = HttpClient.newHttpClient();
    private final String name = UUID.randomUUID().toString();
    private final String password = UUID.randomUUID().toString();

    private HttpResponse<String> call(String path, String token, Object body, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(15));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(expected);
        return response;
    }

    private String registerAndLogin() throws Exception {
        var credentials = Map.of("username", name, "password", password);
        call("/auth/register", null, credentials, 201);
        var response = call("/auth/login", null, credentials, 200);
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        return json.readTree(response.body()).get("accessToken").asText();
    }

    private String token(TestCustomer c) {
        return c.headers().getFirst("Authorization").substring(7);
    }

    private Map<String,Object> transfer(long a, long b) {
        return Map.of("fromAccountId", a, "toAccountId", b, "amount", 10, "idempotencyKey", name);
    }

    @Test
    void authenticationAndLogout() throws Exception {
        String token = registerAndLogin();
        assertThat(db.queryForObject("SELECT password_hash FROM gateway_users WHERE username=?",
                String.class, name)).doesNotContain(password);
        call("/auth/register", null, Map.of("username", name.toUpperCase(Locale.ROOT), "password", password), 409);
        call("/auth/login", null, Map.of("username", name, "password", password + "x"), 401);
        call("/auth/login", null, Map.of("username", name + "x", "password", password), 401);
        call("/auth/logout", token, Map.of(), 204);
        call("/accounts/1", token, null, 401);
    }

    @Test
    void rejectInvalidCredentialsAndPrivilegeFields() throws Exception {
        call("/auth/register", null, Map.of("username", name, "password", "short"), 400);
        call("/auth/register", null, Map.of("username", name, "password", password, "role", "ADMIN"), 400);
        call("/accounts/transfer", null, transfer(1,2), 401);
        call("/accounts", "invalid", Map.of(), 401);
        call("/auth/logout", null, Map.of(), 401);
        verifyNoInteractions(bank);
    }

    @Test
    void expiredOrDisabledSessionsCannotReadAccounts() throws Exception {
        var c = TestCustomer.seed(db, tokens);
        String path = "/accounts/" + c.account(db, 0);
        call(path, token(c), null, 200);
        db.update("UPDATE access_tokens SET expires_at=now() WHERE user_id=?", c.id());
        call(path, token(c), null, 401);
        var fresh = tokens.issue(c.id());
        db.update("UPDATE gateway_users SET enabled=false WHERE id=?", c.id());
        call(path, fresh, null, 401);
    }

    @Test
    void accountCreationUsesOnlyAuthenticatedIdentityAndZeroBalance() throws Exception {
        var token = registerAndLogin();
        var body = new HashMap<String,Object>(Map.of("name","Alice", "currency","INR"));
        var view = json.readTree(call("/accounts", token, body, 201).body());
        assertThat(view.get("balance").decimalValue()).isZero();
        assertThat(view.has("ownerId")).isFalse();
        String path = "/accounts/" + view.get("id").asLong();
        call(path, token, null, 200);
        var other = token(TestCustomer.seed(db, tokens));
        call(path, other, null, 404);
        call("/accounts/999999999", other, null, 404);
        call("/actuator/health", token, null, 403);
        body.put("balance", 500);
        call("/accounts", token, body, 400);
        body.remove("balance");
        body.put("ownerId", 1);
        call("/accounts", token, body, 400);
    }

    @Test
    void authorizeBeforeReplayAndIsolateKeysBetweenCustomers() throws Exception {
        var alice = TestCustomer.seed(db, tokens);
        var bob = TestCustomer.seed(db, tokens);
        long a = alice.account(db,100), b = bob.account(db,50);
        when(bank.submit(any())).thenReturn(ExternalBankService.Outcome.ACCEPTED);
        String path = "/accounts/transfer";
        call(path, token(bob), transfer(a,b), 404);
        verifyNoInteractions(bank);
        call(path, token(alice), transfer(a,b), 200);
        call(path, token(bob), transfer(a,b), 404);
        call(path, token(alice), transfer(a,b), 200);
        call(path, token(bob), transfer(b,a), 200);
        verify(bank, times(2)).submit(any());
        assertThat(db.queryForObject("SELECT count(*) FROM transfer_requests WHERE idempotency_key=?",
                Integer.class, name)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?", Integer.class,a)).isEqualTo(100);
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?", Integer.class,b)).isEqualTo(50);
    }

    @Test
    void databaseRejectsClaimsForAnotherCustomersSender() {
        var alice = TestCustomer.seed(db, tokens);
        var bob = TestCustomer.seed(db, tokens);
        long a = alice.account(db,100), b = bob.account(db,50);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> db.update("""
                INSERT INTO transfer_requests(owner_id,idempotency_key,sender_id,receiver_id,amount)
                VALUES (?,?,?,?,10)
                """, bob.id(), name, a, b))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .hasStackTraceContaining("sender_ownership");
    }

    @Test
    void historicalAccountsAreFrozenInBothDirections() throws Exception {
        var alice = TestCustomer.seed(db, tokens);
        long a = alice.account(db,100);
        long legacy = new TestCustomer(0, null).account(db, 40);
        call("/accounts/" + legacy, token(alice), null, 404);
        call("/accounts/transfer", token(alice), transfer(legacy,a), 404);
        call("/accounts/transfer", token(alice), transfer(a,legacy), 404);
        assertThat(db.queryForObject("SELECT count(*) FROM transfer_requests WHERE idempotency_key=?",
                Integer.class, name)).isZero();
        verifyNoInteractions(bank);
    }

    @Test
    void fundingRequiresAnOwnedVerifiedReceiptAndCannotMintMoney() throws Exception {
        var c = TestCustomer.seed(db,tokens);
        var other = TestCustomer.seed(db,tokens);
        long account = c.account(db,0);
        UUID ref = UUID.randomUUID();
        var body = Map.of("reference",ref);
        String path = "/accounts/funding";
        call(path,null,body,401);
        call(path,token(c),body,404);
        db.update("INSERT INTO funding_receipts(reference,account_id,amount,currency) VALUES (?,?,75,'INR')",
                ref,account);
        call(path,token(other),body,404);
        call(path,token(c),Map.of("reference",ref,"amount",1000),400);
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,account)).isZero();
        var gate = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<String> redeem = () -> {
                gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
                return call(path,token(c),body,200).body();
            };
            var first = pool.submit(redeem);
            var second = pool.submit(redeem);
            assertThat(first.get()).isEqualTo(second.get());
        }
        call(path,token(c),body,200);
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,account)).isEqualTo(75);
        assertThat(db.queryForObject("SELECT count(*) FROM funding_credits WHERE reference=?",Integer.class,ref)).isOne();
    }

    @Test
    void invalidCurrencyAndOverflowCannotConsumeReceipts() throws Exception {
        var c = TestCustomer.seed(db,tokens);
        long account = c.account(db,1);
        for (String currency : List.of("USD","INR")) {
            UUID ref = UUID.randomUUID();
            db.update("""
                    INSERT INTO funding_receipts(reference,account_id,amount,currency)
                    VALUES (?,?,999999999999999.9999,?)
                    """,ref,account,currency);
            call("/accounts/funding",token(c),Map.of("reference",ref),400);
        }
        assertThat(db.queryForObject("SELECT count(*) FROM funding_credits WHERE account_id=?",Integer.class,account)).isZero();
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,account)).isOne();
    }

    @Test
    void onlyInitiatorCanPollAndDeclinedPaymentCannotRestart() throws Exception {
        var alice = TestCustomer.seed(db,tokens);
        var bob = TestCustomer.seed(db,tokens);
        long a = alice.account(db,100), b = bob.account(db,0);
        when(bank.submit(any())).thenReturn(ExternalBankService.Outcome.DECLINED);
        var result = call("/accounts/transfer",token(alice),transfer(a,b),422);
        var id = json.readTree(result.body()).get("paymentId").asText();
        String path = "/accounts/payments/" + id;
        call(path,null,null,401);
        call(path,token(bob),null,404);
        assertThat(call(path,token(alice),null,200).body()).contains("DECLINED");
        assertThat(call("/accounts/transfer",token(alice),transfer(a,b),422).body()).isEqualTo(result.body());
        verify(bank).submit(any());
    }

    @Test
    void ledgerPagesArePrivateAndStableAcrossNewerInserts() throws Exception {
        var alice = TestCustomer.seed(db,tokens);
        var bob = TestCustomer.seed(db,tokens);
        long a = alice.account(db,100), b = bob.account(db,0);
        String path = "/accounts/" + a + "/ledger";
        call(path,null,null,401);
        call(path,token(bob),null,404);
        call(path+"?before=0",token(alice),null,400);
        assertThat(json.readTree(call(path,token(alice),null,200).body()).get("entries").size()).isZero();
        db.update("""
                INSERT INTO transfer_requests(owner_id,idempotency_key,sender_id,receiver_id,amount,status,historical)
                SELECT ?, 'page-'||g, ?, ?, 1,'SUCCEEDED',true FROM generate_series(1,55) g
                """,alice.id(),a,b);
        db.update("""
                INSERT INTO transactions(request_owner_id,idempotency_key,account_id,amount,type,timestamp)
                SELECT owner_id,idempotency_key,CASE WHEN leg='DEBIT' THEN sender_id ELSE receiver_id END,
                       amount,leg,now() FROM transfer_requests CROSS JOIN (VALUES ('DEBIT'),('CREDIT')) t(leg)
                WHERE owner_id=?
                """,alice.id());
        var first = json.readTree(call(path,token(alice),null,200).body());
        assertThat(first.get("entries").size()).isEqualTo(50);
        long cursor = first.get("nextBefore").asLong();
        assertThat(first.get("entries").get(49).get("id").asLong()).isEqualTo(cursor);
        when(bank.submit(any())).thenReturn(ExternalBankService.Outcome.ACCEPTED);
        call("/accounts/transfer",token(alice),transfer(a,b),200);
        var last = json.readTree(call(path+"?before="+cursor,token(alice),null,200).body());
        assertThat(last.get("entries").size()).isEqualTo(5);
        assertThat(last.get("nextBefore").isNull()).isTrue();
        for (var row : last.get("entries")) {
            assertThat(row.get("id").asLong()).isLessThan(cursor);
            assertThat(row.get("type").asText()).isEqualTo("DEBIT");
            assertThat(row.has("idempotencyKey")).isFalse();
        }
        var credits = json.readTree(call("/accounts/"+b+"/ledger",token(bob),null,200).body());
        assertThat(credits.get("entries").get(0).get("type").asText()).isEqualTo("CREDIT");
    }
}

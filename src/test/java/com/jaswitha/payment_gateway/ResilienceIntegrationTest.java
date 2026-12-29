package com.jaswitha.payment_gateway;

import com.jaswitha.payment_gateway.repository.AccountRepository;
import com.jaswitha.payment_gateway.repository.TransactionRepository;
import com.jaswitha.payment_gateway.security.TokenStore;
import com.jaswitha.payment_gateway.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.*;
import static com.jaswitha.payment_gateway.service.ExternalBankService.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:tc:postgresql:15-alpine:///resilience",
        "payments.limits.credentials=2","payments.limits.writes=1","payments.limits.reads=2" })
@ActiveProfiles("test")
class ResilienceIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired AccountRepository accounts;
    @Autowired TransactionRepository ledger;
    @Autowired TokenStore tokens;
    @Autowired TestRestTemplate http;
    @Autowired ExternalBankService simulator;
    private final ExternalBankService bank = mock(ExternalBankService.class);
    private ProviderGuard guard;
    private PaymentWorker worker;
    private TestCustomer customer;
    private long sender,receiver;

    @BeforeEach
    void setup() {
        customer = TestCustomer.seed(db,tokens);
        sender = customer.account(db,100);
        receiver = customer.account(db,0);
        guard = new ProviderGuard(bank,2,500,15000);
        worker = new PaymentWorker(db,tx,guard,accounts,ledger);
    }

    @AfterEach void close() { guard.close(); }

    private UUID pending() {
        UUID id = db.queryForObject("""
                INSERT INTO transfer_requests(owner_id,idempotency_key,sender_id,receiver_id,amount)
                VALUES (?,?,?,?,10) RETURNING payment_id
                """,UUID.class,customer.id(),UUID.randomUUID().toString(),sender,receiver);
        db.update("UPDATE accounts SET held=held+10 WHERE id=?",sender);
        db.update("UPDATE accounts SET incoming=incoming+10 WHERE id=?",receiver);
        db.update("INSERT INTO payment_outbox(payment_id) VALUES (?)",id);
        return id;
    }

    private void checkHold(UUID id,String state,String error,int attempts) {
        assertThat(db.queryForObject("""
                SELECT count(*) FROM transfer_requests r JOIN payment_outbox o USING(payment_id)
                WHERE payment_id=? AND status=? AND last_error=? AND attempts=? AND lease IS NULL
                """,Integer.class,id,state,error,attempts)).isOne();
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,sender)).isEqualTo(100);
        assertThat(db.queryForObject("SELECT held FROM accounts WHERE id=?",Integer.class,sender)).isPositive();
    }

    @Test
    void timeoutAfterProviderCommitSettlesOnceOnLookup() {
        UUID id = pending();
        var release = new CountDownLatch(1);
        when(bank.submit(any())).thenAnswer(call -> {
            var outcome = simulator.submit(call.getArgument(0));
            try { release.await(5,TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            return outcome;
        });
        when(bank.lookup(any())).thenAnswer(call -> simulator.lookup(call.getArgument(0)));
        try {
            worker.dispatch(id);
            checkHold(id,"PENDING","TIMEOUT",1);
            assertThat(db.queryForObject("SELECT count(*) FROM simulated_bank WHERE payment_id=?",Integer.class,id)).isOne();
        } finally {
            release.countDown();
        }
        db.update("UPDATE payment_outbox SET due_at=now() WHERE payment_id=?",id);
        worker.dispatch(id);
        worker.dispatch(id);
        verify(bank).submit(any());
        verify(bank).lookup(any());
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,sender)).isEqualTo(90);
        assertThat(db.queryForObject("SELECT held FROM accounts WHERE id=?",Integer.class,sender)).isZero();
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,receiver)).isEqualTo(10);
        assertThat(db.queryForObject("SELECT count(*) FROM transactions WHERE account_id IN (?,?)",
                Integer.class,sender,receiver)).isEqualTo(2);
    }

    @Test
    void openCircuitDefersWithoutBurningAttempts() {
        when(bank.submit(any())).thenThrow(new RuntimeException("offline"));
        for (int i=0;i<4;i++) {
            UUID id = pending();
            worker.dispatch(id);
            checkHold(id,"PENDING","TRANSIENT",1);
        }
        UUID blocked = pending();
        worker.dispatch(blocked);
        checkHold(blocked,"PENDING","CIRCUIT_OPEN",0);
        verify(bank,times(4)).submit(any());
    }

    @Test
    void invalidProviderRequestGoesStraightToLookupOnlyReview() {
        UUID id = pending();
        when(bank.submit(any())).thenThrow(new IllegalArgumentException());
        worker.dispatch(id);
        checkHold(id,"REVIEW","INVALID",1);
        db.update("UPDATE payment_outbox SET due_at=now() WHERE payment_id=?",id);
        when(bank.lookup(any())).thenReturn(ABSENT);
        worker.dispatch(id);
        verify(bank).submit(any());
        verify(bank).lookup(any());
        checkHold(id,"REVIEW","UNRESOLVED",2);
    }

    @Test
    void transferLimitAppliesAcrossSessionsAndPreservesReadsAndLogout() {
        var request = Map.of("fromAccountId",sender,"toAccountId",receiver,
                "amount",10,"idempotencyKey",UUID.randomUUID().toString());
        String path = "/accounts/transfer";
        assertThat(http.postForEntity(path,new HttpEntity<>(request,customer.headers()),String.class)
                .getStatusCode().value()).isEqualTo(200);
        var second = new HttpHeaders();
        second.setBearerAuth(tokens.issue(customer.id()));
        var limited = http.postForEntity(path,new HttpEntity<>(Map.of("fromAccountId",sender,
                "toAccountId",receiver,"amount",5,"idempotencyKey","another"),second),String.class);
        assertThat(limited.getStatusCode().value()).isEqualTo(429);
        assertThat(limited.getHeaders().getFirst("Retry-After")).isNotBlank();
        assertThat(limited.getBody()).contains("RATE_LIMITED");
        assertThat(db.queryForObject("SELECT count(*) FROM transfer_requests WHERE sender_id=?",
                Integer.class,sender)).isOne();
        for (int expected : List.of(200,200,429)) {
            assertThat(http.exchange("/accounts/"+sender,HttpMethod.GET,new HttpEntity<>(second),String.class)
                    .getStatusCode().value()).isEqualTo(expected);
        }
        assertThat(http.postForEntity("/auth/logout",new HttpEntity<>(second),String.class)
                .getStatusCode().value()).isEqualTo(204);
        var other = TestCustomer.seed(db,tokens);
        assertThat(http.postForEntity("/accounts",new HttpEntity<>(Map.of("name","B","currency","INR"),
                other.headers()),String.class).getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void loginAndRegistrationSharePeerBudget() {
        for (String route : List.of("/auth/login","/auth/register")) {
            assertThat(http.postForEntity(route,Map.of(),String.class).getStatusCode().value()).isEqualTo(400);
        }
        var headers = new HttpHeaders();
        headers.set("X-Forwarded-For","192.0.2.7");
        var response = http.postForEntity("/auth/login",new HttpEntity<>(Map.of(),headers),String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(429);
    }

    @Test
    void fullPoolPreservesAttemptBudgetAndRetryCompletes() throws Exception {
        guard.close();
        guard = new ProviderGuard(bank,1,5000,15000);
        worker = new PaymentWorker(db,tx,guard,accounts,ledger);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(bank.submit(any())).thenAnswer(call -> {
            entered.countDown();
            if (!release.await(4,TimeUnit.SECONDS)) throw new IllegalStateException();
            return ACCEPTED;
        });
        UUID first = pending();
        UUID waiting = pending();
        try (var caller = Executors.newSingleThreadExecutor()) {
            var active = caller.submit(() -> worker.dispatch(first));
            try {
                assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
                worker.dispatch(waiting);
                checkHold(waiting,"PENDING","BUSY",0);
            } finally {
                release.countDown();
            }
            active.get(5,TimeUnit.SECONDS);
        }
        db.update("UPDATE payment_outbox SET due_at=now() WHERE payment_id=?",waiting);
        worker.dispatch(waiting);
        verify(bank,times(2)).submit(any());
        verify(bank,never()).lookup(any());
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,sender)).isEqualTo(80);
        assertThat(db.queryForObject("SELECT held FROM accounts WHERE id=?",Integer.class,sender)).isZero();
    }

    @Test
    void mismatchedRecordCannotCauseAnotherSubmission() {
        UUID id = pending();
        db.update("UPDATE payment_outbox SET attempts=1 WHERE payment_id=?",id);
        when(bank.lookup(any())).thenReturn(UNKNOWN,ABSENT);
        worker.dispatch(id);
        checkHold(id,"REVIEW","UNRESOLVED",2);
        db.update("UPDATE payment_outbox SET due_at=now() WHERE payment_id=?",id);
        worker.dispatch(id);
        checkHold(id,"REVIEW","UNRESOLVED",3);
        verify(bank,never()).submit(any());
    }
}

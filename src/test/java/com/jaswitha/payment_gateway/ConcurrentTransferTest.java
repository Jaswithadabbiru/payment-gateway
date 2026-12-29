package com.jaswitha.payment_gateway;

import com.jaswitha.payment_gateway.dto.PaymentRequest;
import com.jaswitha.payment_gateway.security.TokenStore;
import org.springframework.http.HttpEntity;
import com.jaswitha.payment_gateway.service.ExternalBankService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ConcurrentTransferTest {
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate sql;
    @Autowired TokenStore tokens;
    TestCustomer customer;
    @MockBean ExternalBankService bank;

    private final String key = UUID.randomUUID().toString();
    private Long a, b;

    @BeforeEach
    void seed() {
        customer = TestCustomer.seed(sql, tokens);
        a = customer.account(sql, 100);
        b = customer.account(sql, 50);
    }

    private PaymentRequest payment(String k, String amount) {
        return PaymentRequest.builder().fromAccountId(a).toAccountId(b)
                .amount(new BigDecimal(amount)).idempotencyKey(k).build();
    }

    private int post(PaymentRequest request) {
        return http.postForEntity("/accounts/transfer", new HttpEntity<>(request, customer.headers()), String.class).getStatusCode().value();
    }

    private List<Integer> race(List<PaymentRequest> requests) throws Exception {
        var gate = new CyclicBarrier(requests.size());
        var pool = Executors.newFixedThreadPool(requests.size());
        try {
            var tasks = requests.stream().map(request -> (Callable<Integer>) () -> {
                gate.await(10, TimeUnit.SECONDS);
                return post(request);
            }).toList();
            var futures = pool.invokeAll(tasks, 30, TimeUnit.SECONDS);
            var results = new java.util.ArrayList<Integer>();
            for (var future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private void balances(String first, String second) {
        assertThat(sql.queryForObject("SELECT balance FROM accounts WHERE id=?", BigDecimal.class, a))
                .isEqualByComparingTo(first);
        assertThat(sql.queryForObject("SELECT balance FROM accounts WHERE id=?", BigDecimal.class, b))
                .isEqualByComparingTo(second);
    }

    private void counts(int transfers) {
        assertThat(sql.queryForObject("SELECT count(*) FROM transfer_requests WHERE sender_id IN (?,?)",
                Integer.class, a, b)).isEqualTo(transfers);
        assertThat(sql.queryForObject("SELECT count(*) FROM transactions WHERE account_id IN (?,?)",
                Integer.class, a, b)).isEqualTo(2 * transfers);
    }

    @Test
    void simultaneousRetriesCommitOnePairAndReplaySuccess() throws Exception {
        assertThat(race(Collections.nCopies(8, payment(key, "25")))).containsOnly(200);
        assertThat(post(payment(key, "25.00"))).isEqualTo(200);
        balances("75", "75");
        counts(1);
        assertThat(sql.queryForList("""
                SELECT type FROM transactions WHERE idempotency_key=? AND amount=25
                AND ((account_id=? AND type='DEBIT') OR (account_id=? AND type='CREDIT'))
                """, String.class, key, a, b)).containsExactlyInAnyOrder("DEBIT", "CREDIT");
        verify(bank, times(1)).processPayment();
    }

    @Test
    void retryWaitsForUncommittedOwnerAndTakesOverAfterRollback() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            if (!release.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError("Test did not release owner");
            }
            throw new RuntimeException("Simulated rejection");
        }).doNothing().when(bank).processPayment();

        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> post(payment(key, "25")));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var retry = pool.submit(() -> post(payment(key, "25")));
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() ->
                    Boolean.TRUE.equals(sql.queryForObject("""
                            SELECT EXISTS (SELECT FROM pg_stat_activity
                              WHERE datname = current_database()
                                AND query ILIKE '%INSERT INTO transfer_requests%'
                                AND cardinality(pg_blocking_pids(pid)) > 0)
                            """, Boolean.class)));
            release.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(500);
            assertThat(retry.get(10, TimeUnit.SECONDS)).isEqualTo(200);
            balances("75", "75");
            counts(1);
            verify(bank, times(2)).processPayment();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void competingPayloadsCannotShareAKey() throws Exception {
        var codes = race(List.of(payment(key, "10"), payment(key, "20")));
        assertThat(codes).containsExactlyInAnyOrder(200, 409);
        if (codes.get(0) == 200) {
            balances("90", "60");
        } else {
            balances("80", "70");
        }
        counts(1);
        verify(bank).processPayment();
    }

    @Test
    void differentKeysCannotOverdraw() throws Exception {
        assertThat(race(List.of(payment(key, "80"), payment(key + "x", "80"))))
                .containsExactlyInAnyOrder(200, 400);
        balances("20", "130");
        counts(1);
        verify(bank).processPayment();
    }

    @Test
    void oppositeDirectionsAndSuffixKeysRemainIndependent() throws Exception {
        var reverse = payment(key + "-CREDIT", "10");
        reverse.setFromAccountId(b);
        reverse.setToAccountId(a);
        assertThat(race(List.of(payment(key, "30"), reverse))).containsExactly(200, 200);
        balances("80", "70");
        counts(2);
        verify(bank, times(2)).processPayment();
    }

    @Test
    void failureReleasesClaimForRetry() {
        doThrow(new RuntimeException("simulated")).doNothing().when(bank).processPayment();
        assertThat(post(payment(key, "25"))).isEqualTo(500);
        balances("100", "50");
        counts(0);
        assertThat(post(payment(key, "25"))).isEqualTo(200);
        balances("75", "75");
        counts(1);
    }

    @Test
    void invalidPrecisionAndBlankKeysNeverReachBank() {
        assertThat(post(payment(key, "0.00001"))).isEqualTo(400);
        assertThat(post(payment(" ", "1"))).isEqualTo(400);
        balances("100", "50");
        counts(0);
        verifyNoInteractions(bank);
    }
}

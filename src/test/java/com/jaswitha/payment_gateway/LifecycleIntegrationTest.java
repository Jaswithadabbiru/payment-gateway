package com.jaswitha.payment_gateway;

import com.jaswitha.payment_gateway.security.CurrentUser;
import com.jaswitha.payment_gateway.security.TokenStore;
import com.jaswitha.payment_gateway.service.*;
import com.jaswitha.payment_gateway.service.ExternalBankService.Order;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;

import static com.jaswitha.payment_gateway.service.ExternalBankService.Outcome.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
class LifecycleIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired AccountService accounts;
    @Autowired PaymentWorker worker;
    @Autowired ExternalBankService bank;
    @Autowired TokenStore tokens;
    @Autowired TransactionTemplate tx;
    @MockBean CurrentUser user;
    long a,b;
    final String key = UUID.randomUUID().toString();
    final BigDecimal amount = new BigDecimal("25");

    @BeforeEach
    void setup() {
        var customer = TestCustomer.seed(db,tokens);
        when(user.id()).thenReturn(customer.id());
        a = customer.account(db,100);
        b = customer.account(db,50);
    }

    UUID reserve() {
        return accounts.transfer(a,b,amount,key).paymentId();
    }

    Order order(UUID id) {
        return new Order(id,a,b,amount,"INR");
    }

    void check(UUID id,String state,int balance,int held,int legs,int pending) {
        assertThat(accounts.status(id).status()).isEqualTo(state);
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,a)).isEqualTo(balance);
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,b)).isEqualTo(150-balance);
        assertThat(db.queryForObject("SELECT held FROM accounts WHERE id=?",Integer.class,a)).isEqualTo(held);
        assertThat(db.queryForObject("SELECT incoming FROM accounts WHERE id=?",Integer.class,b)).isEqualTo(held);
        assertThat(db.queryForObject("SELECT count(*) FROM transactions WHERE idempotency_key=?",Integer.class,key))
                .isEqualTo(legs);
        assertThat(db.queryForObject("SELECT count(*) FROM payment_outbox WHERE payment_id=?",Integer.class,id))
                .isEqualTo(pending);
    }

    @Test
    void reservationAndOutboxRollbackTogether() {
        tx.executeWithoutResult(status -> {
            reserve();
            status.setRollbackOnly();
        });
        assertThat(db.queryForObject("SELECT count(*) FROM transfer_requests WHERE sender_id=?",Integer.class,a)).isZero();
        assertThat(db.queryForObject("SELECT held FROM accounts WHERE id=?",Integer.class,a)).isZero();
        assertThat(db.queryForObject("SELECT incoming FROM accounts WHERE id=?",Integer.class,b)).isZero();
    }

    @Test
    void twoWorkersRecoverCrashAfterReservation() throws Exception {
        UUID id = reserve();
        check(id,"PENDING",100,25,0,1);
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Void> task = () -> {
                gate.await(5,TimeUnit.SECONDS);
                worker.dispatch(id);
                return null;
            };
            var first = pool.submit(task);
            var second = pool.submit(task);
            first.get(10,TimeUnit.SECONDS);
            second.get(10,TimeUnit.SECONDS);
        }
        check(id,"SUCCEEDED",75,0,2,0);
        assertThat(bank.submit(order(id))).isEqualTo(ACCEPTED);
        assertThat(bank.submit(new Order(id,a,b,BigDecimal.ONE,"INR"))).isEqualTo(UNKNOWN);
        assertThat(db.queryForObject("SELECT count(*) FROM simulated_bank WHERE payment_id=?",Integer.class,id)).isOne();
    }

    @Test
    void recoverExpiredLeaseAfterProviderCommit() {
        UUID id = reserve();
        assertThat(bank.submit(order(id))).isEqualTo(ACCEPTED);
        db.update("UPDATE payment_outbox SET attempts=1,lease=gen_random_uuid(),due_at=now() WHERE payment_id=?",id);
        worker.sweep();
        worker.dispatch(id);
        check(id,"SUCCEEDED",75,0,2,0);
        assertThat(reserve()).isEqualTo(id);
    }

    @Test
    void confirmedDeclineReleasesHoldAndRemainsFinal() {
        UUID id = reserve();
        db.update("INSERT INTO simulated_bank VALUES (?,?,?,?,?,?)",id,a,b,amount,"INR","DECLINED");
        worker.dispatch(id);
        check(id,"DECLINED",100,0,0,0);
        assertThat(accounts.transfer(a,b,amount,key).httpStatus()).isEqualTo(422);
    }

    @Test
    void missingProviderRecordAllowsSafeRetry() {
        UUID id = reserve();
        db.update("UPDATE payment_outbox SET attempts=1 WHERE payment_id=?",id);
        worker.dispatch(id);
        check(id,"SUCCEEDED",75,0,2,0);
    }

    @Test
    void exhaustedRetriesHoldFundsUntilConfirmedByLookup() {
        UUID id = reserve();
        db.update("UPDATE payment_outbox SET attempts=5 WHERE payment_id=?",id);
        worker.dispatch(id);
        check(id,"REVIEW",100,25,0,1);
        assertThat(bank.lookup(order(id))).isEqualTo(ABSENT);
        bank.submit(order(id));
        db.update("UPDATE payment_outbox SET due_at=now() WHERE payment_id=?",id);
        worker.dispatch(id);
        check(id,"SUCCEEDED",75,0,2,0);
    }

    @Test
    void settlementFailureRollsBackFirstLegAndRecoversFromBank() {
        UUID id = reserve();
        // A temporary test-only rule rejects the second ledger write for this fixture.
        db.execute("ALTER TABLE transactions ADD CONSTRAINT test_credit_failure CHECK "
                + "(account_id <> " + b + " OR type <> 'CREDIT')");
        try {
            assertThatThrownBy(() -> worker.dispatch(id))
                    .hasStackTraceContaining("test_credit_failure");
            assertThat(bank.lookup(order(id))).isEqualTo(ACCEPTED);
            check(id,"PENDING",100,25,0,1);
        } finally {
            db.execute("ALTER TABLE transactions DROP CONSTRAINT test_credit_failure");
        }
        db.update("UPDATE payment_outbox SET due_at=now() WHERE payment_id=?",id);
        worker.dispatch(id);
        check(id,"SUCCEEDED",75,0,2,0);
    }

    @Test
    void reconciliationDetectsDriftWithoutMutatingBalances() {
        UUID id = reserve();
        worker.dispatch(id);
        String issues = "SELECT reason FROM payment_exceptions WHERE account_id=?";
        assertThat(db.queryForList(issues,String.class,a)).isEmpty();
        tx.executeWithoutResult(status -> {
            db.update("UPDATE accounts SET held=2 WHERE id=?",a);
            db.update("UPDATE transactions SET amount=10 WHERE account_id=?",a);
            db.update("UPDATE simulated_bank SET outcome='DECLINED' WHERE payment_id=?",id);
            assertThat(db.queryForList(issues,String.class,a)).containsExactlyInAnyOrder(
                    "LEDGER_MISMATCH","HOLD_MISMATCH","PROVIDER_MISMATCH");
            assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,a)).isEqualTo(75);
            status.setRollbackOnly();
        });
        check(id,"SUCCEEDED",75,0,2,0);
    }
}

package com.jaswitha.payment_gateway;

import com.jaswitha.payment_gateway.security.CurrentUser;
import com.jaswitha.payment_gateway.security.TokenStore;
import com.jaswitha.payment_gateway.service.AccountService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = "payments.scheduler=true")
@ActiveProfiles("test")
class ScheduledRecoveryTest {
    @Autowired AccountService accounts;
    @Autowired TokenStore tokens;
    @Autowired JdbcTemplate db;
    @MockBean CurrentUser user;

    @Test
    void schedulerCompletesReservationWithoutHttpDispatch() {
        var customer = TestCustomer.seed(db,tokens);
        when(user.id()).thenReturn(customer.id());
        long a = customer.account(db,100);
        long b = customer.account(db,0);
        var pending = accounts.transfer(a,b,BigDecimal.TEN,UUID.randomUUID().toString());
        assertThat(pending.httpStatus()).isEqualTo(202);
        org.awaitility.Awaitility.await().atMost(15, TimeUnit.SECONDS).untilAsserted(() ->
                assertThat(accounts.status(pending.paymentId()).status()).isEqualTo("SUCCEEDED"));
        assertThat(db.queryForObject("SELECT balance FROM accounts WHERE id=?",Integer.class,b)).isEqualTo(10);
    }
}

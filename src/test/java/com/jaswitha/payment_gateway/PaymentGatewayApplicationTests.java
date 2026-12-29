package com.jaswitha.payment_gateway;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class PaymentGatewayApplicationTests {
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate sql;

    @Test
    void contextLoads() {
    }

    @Test
    void migrationPreservesLegacyKeysAndRejectsDuplicateClaims() {
        Flyway.configure().dataSource(dataSource).schemas("legacy").target("1").load().migrate();
        sql.update("""
                INSERT INTO legacy.accounts (id, name, currency, balance, version)
                VALUES (1, 'Sender', 'INR', 95, 1), (2, 'Receiver', 'INR', 5, 1)
                """);
        sql.update("""
                INSERT INTO legacy.transactions(account_id,amount,type,timestamp,idempotency_key)
                VALUES (1,5,'DEBIT',now(),'abc'), (2,5,'CREDIT',now(),'abc-CREDIT')
                """);
        Flyway.configure().dataSource(dataSource).schemas("legacy").load().migrate();
        assertThat(sql.queryForObject("""
                SELECT count(*) FROM legacy.transfer_requests WHERE idempotency_key='abc'
                AND sender_id=1 AND receiver_id=2 AND amount=5 AND owner_id=0 AND status='SUCCEEDED'
                """, Integer.class)).isEqualTo(1);
        assertThat(sql.queryForObject("""
                SELECT count(*) FROM legacy.transactions WHERE idempotency_key='abc'
                """, Integer.class)).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT count(*) FROM legacy.payment_outbox", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT count(*) FROM legacy.payment_exceptions", Integer.class)).isZero();
        assertThatThrownBy(() -> sql.update("""
                INSERT INTO legacy.transfer_requests VALUES ('abc', 1, 2, 10, 0)
                """)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void migrationRefusesOrphanedDebit() {
        Flyway.configure().dataSource(dataSource).schemas("orphan").target("1").load().migrate();
        sql.update("""
                INSERT INTO orphan.transactions(account_id,amount,type,timestamp,idempotency_key)
                VALUES (1,5,'DEBIT',now(),'abc')
                """);
        assertThatThrownBy(() -> Flyway.configure().dataSource(dataSource)
                .schemas("orphan").load().migrate())
                .isInstanceOf(FlywayException.class).hasStackTraceContaining("Reconcile legacy");
    }
}

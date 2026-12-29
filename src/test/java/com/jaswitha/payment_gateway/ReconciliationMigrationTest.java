package com.jaswitha.payment_gateway;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class ReconciliationMigrationTest {
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate sql;

    @Test
    void auditPreservesOldResultsIncludingMissingUnexpectedAndIncorrectLegs() {
        Flyway.configure().dataSource(dataSource).schemas("auditcheck").target("5").load().migrate();
        sql.update("""
                INSERT INTO auditcheck.accounts(name,balance,currency,owner_id,version)
                VALUES ('Sender',100,'INR',0,0),('Receiver',0,'INR',0,0)
                """);
        sql.update("""
                INSERT INTO auditcheck.transfer_requests(owner_id,idempotency_key,sender_id,receiver_id,
                    amount,status,historical)
                SELECT 0,'key'||i,1,2,10,CASE i WHEN 5 THEN 'DECLINED' WHEN 6 THEN 'REVIEW'
                    ELSE 'SUCCEEDED' END,true FROM generate_series(1,6) i
                """);
        sql.update("""
                INSERT INTO auditcheck.transactions(request_owner_id,idempotency_key,account_id,amount,type,timestamp)
                SELECT 0,'key'||i,CASE WHEN leg='DEBIT' OR i=3 THEN 1 ELSE 2 END,
                    CASE WHEN i=4 THEN 9 ELSE 10 END,leg,now()
                FROM generate_series(1,6) i CROSS JOIN (VALUES ('DEBIT'),('CREDIT')) t(leg)
                WHERE i<>2 OR leg='DEBIT'
                """);
        String report = "SELECT * FROM auditcheck.payment_exceptions ORDER BY reason,payment_id,account_id";
        var before = sql.queryForList(report);
        assertThat(before.stream().filter(row -> "LEDGER_MISMATCH".equals(row.get("reason"))).count()).isEqualTo(5);
        Flyway.configure().dataSource(dataSource).schemas("auditcheck").target("6").load().migrate();
        assertThat(sql.queryForList(report)).isEqualTo(before);
    }

    @Test
    void applicationUsesConfiguredFixedHikariPool() throws Exception {
        var pool = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class);
        assertThat(pool.getMaximumPoolSize()).isEqualTo(Integer.parseInt(System.getenv().getOrDefault("DB_POOL_SIZE","10")));
        assertThat(pool.getMinimumIdle()).isEqualTo(pool.getMaximumPoolSize());
        assertThat(pool.getConnectionTimeout()).isEqualTo(3000);
    }
}

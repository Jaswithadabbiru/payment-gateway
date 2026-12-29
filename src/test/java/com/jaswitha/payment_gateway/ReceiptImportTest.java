package com.jaswitha.payment_gateway;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;

class ReceiptImportTest {
    @Test
    void importerAcceptsIdenticalReplayAndRejectsInvalidReceipts() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:15-alpine")) {
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            pg.copyFileToContainer(MountableFile.forHostPath("ops/import_verified_receipt.sql"),"/tmp/import.sql");
            var setup = pg.execInContainer("psql","-U",pg.getUsername(),"-d",pg.getDatabaseName(),"-c","""
                    INSERT INTO gateway_users(username,password_hash) VALUES ('fixture','test');
                    INSERT INTO accounts(owner_id,name,balance,currency,version) VALUES (1,'Alice',0,'INR',0)
                    """);
            assertThat(setup.getExitCode()).as(setup.getStderr()).isZero();
            assertThat(run(pg,"1","25")).isZero();
            assertThat(run(pg,"1","25.00")).isZero();
            assertThat(run(pg,"1","26")).isNotZero();
            assertThat(run(pg,"1","25.00001")).isNotZero();
            assertThat(run(pg,"999","25")).isNotZero();
        }
    }

    private int run(PostgreSQLContainer<?> pg,String account,String amount) throws Exception {
        return pg.execInContainer("psql","-U",pg.getUsername(),"-d",pg.getDatabaseName(),
                "-v","reference=393cb80f-437d-49b6-aad0-4a18833fb362","-v","account_id="+account,
                "-v","amount="+amount,"-v","currency=INR","-f","/tmp/import.sql").getExitCode();
    }
}

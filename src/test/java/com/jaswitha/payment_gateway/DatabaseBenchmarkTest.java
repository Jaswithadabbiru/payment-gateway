package com.jaswitha.payment_gateway;

import com.fasterxml.jackson.databind.*;
import com.zaxxer.hikari.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/** Disposable PostgreSQL only. Timings are evidence, never pass/fail thresholds. */
class DatabaseBenchmarkTest {
    private static final int CLIENTS = 16;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HOLD = """
            SELECT sender_id,sum(amount) FROM transfer_requests
            WHERE status IN ('PENDING','REVIEW') GROUP BY sender_id
            """;
    private static final String HISTORY = """
            SELECT id, type, amount, timestamp FROM transactions
            WHERE account_id=42 AND id<180000 ORDER BY id DESC LIMIT 51
            """;
    private static final String POLL = """
            SELECT payment_id FROM payment_outbox WHERE due_at <= now() ORDER BY due_at LIMIT 32
            """;
    private static final String AUDIT = "SELECT count(*) FROM payment_exceptions";
    private static final String ONE = "SELECT * FROM accounts WHERE id=? FOR NO KEY UPDATE";
    private static final String PAIR = "SELECT * FROM accounts WHERE id IN (?,?) ORDER BY id FOR NO KEY UPDATE";

    @Test
    void compare() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:15-alpine")) {
            pg.start();
            migrate(pg,"5");
            try (var conn = DriverManager.getConnection(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());
                 var sql = conn.createStatement()) {
                seed(sql);
                report(sql,"V5");
                migrate(pg,"6");
                report(sql,"V6");
                try (var rs = sql.executeQuery("""
                        SELECT pg_relation_size('open_transfer_holds'),pg_relation_size('account_ledger_page')
                        """)) {
                    rs.next();
                    System.out.printf("DB5 index_bytes holds=%d ledger=%d%n",rs.getLong(1),rs.getLong(2));
                }
                comparePools(pg);
                verifyPoolRecovery(pg);
            }
        }
    }

    private void migrate(PostgreSQLContainer<?> pg,String target) {
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword())
                .target(target).load().migrate();
    }

    private void seed(Statement s) throws SQLException {
        s.execute("INSERT INTO gateway_users(username,password_hash) VALUES ('fixture','test')");
        s.execute("""
                INSERT INTO accounts(name,balance,currency,version,owner_id)
                SELECT 'a'||g,100000,'INR',0,1 FROM generate_series(1,2000) g
                """);
        s.execute("""
                INSERT INTO transfer_requests(owner_id,idempotency_key,payment_id,sender_id,receiver_id,
                    amount,status,historical)
                SELECT 1,'k'||g,md5(g::text)::uuid,(g-1)%2000+1,g%2000+1,1,
                    CASE WHEN g%100=0 THEN 'PENDING' ELSE 'SUCCEEDED' END,g%100<>0
                FROM generate_series(1,100000) g
                """);
        s.execute("""
                INSERT INTO transactions(account_id,amount,type,timestamp,idempotency_key,request_owner_id)
                SELECT CASE WHEN leg='DEBIT' THEN sender_id ELSE receiver_id END,amount,leg,now(),idempotency_key,1
                FROM transfer_requests CROSS JOIN (VALUES ('DEBIT'),('CREDIT')) AS t(leg)
                WHERE status='SUCCEEDED' ORDER BY substring(idempotency_key,2)::int,leg
                """);
        s.execute("""
                INSERT INTO payment_outbox(payment_id,due_at)
                SELECT payment_id,now()-sender_id*interval '1 second'
                FROM transfer_requests WHERE status='PENDING'
                """);
        s.execute("UPDATE accounts SET held=50 WHERE id%100=0");
        s.execute("UPDATE accounts SET incoming=50 WHERE id%100=1");
        for (String table : List.of("accounts","transfer_requests","transactions","payment_outbox")) {
            s.execute("VACUUM ANALYZE "+table);
        }
        s.execute("SET jit=off");
        s.execute("SET max_parallel_workers_per_gather=0");
    }

    private void report(Statement s,String stage) throws Exception {
        try (var rs = s.executeQuery(AUDIT)) {
            rs.next();
            assertThat(rs.getInt(1)).isZero();
        }
        plan(s,stage,"holds",HOLD,9);
        plan(s,stage,"history",HISTORY,9);
        plan(s,stage,"poll",POLL,9);
        plan(s,stage,"audit",AUDIT,5);
        // Isolate ledger write costs. Roll back each 2,000-leg batch on the disposable fixture.
        String batch = """
                INSERT INTO transactions(request_owner_id,idempotency_key,account_id,amount,type,timestamp)
                SELECT 1,'k'||(100*g),CASE WHEN leg='DEBIT' THEN (100*g-1)%2000+1 ELSE 100*g%2000+1 END,
                       1,leg,now() FROM generate_series(1,1000) g CROSS JOIN (VALUES ('DEBIT'),('CREDIT')) t(leg)
                """;
        var c = s.getConnection();
        c.setAutoCommit(false);
        try {
            plan(s,stage,"insert",batch,7);
        } finally {
            c.rollback();
            c.setAutoCommit(true);
        }
        s.execute("VACUUM ANALYZE transactions");
    }

    private void plan(Statement s,String stage,String label,String query,int n) throws Exception {
        double[] samples = new double[n];
        JsonNode plan = null;
        for (int i=-2;i<n;i++) {
            try (var rs=s.executeQuery("EXPLAIN (ANALYZE,BUFFERS,TIMING OFF,FORMAT JSON) "+query)) {
                rs.next();
                JsonNode root = JSON.readTree(rs.getString(1)).get(0);
                plan = root.get("Plan");
                if (i>=0) samples[i] = root.get("Execution Time").asDouble();
            }
            if (!s.getConnection().getAutoCommit()) s.getConnection().rollback();
        }
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT,
                "DB5 plan %s %s median_ms=%.3f blocks=%d temp_written=%d rows=%d nodes=%s indexes=%s samples=%s%n",
                stage,label,samples[n/2],plan.path("Shared Hit Blocks").asInt()+plan.path("Shared Read Blocks").asInt(),
                plan.path("Temp Written Blocks").asInt(),plan.path("Actual Rows").asInt(),
                plan.findValuesAsText("Node Type"),plan.findValuesAsText("Index Name"),Arrays.toString(samples));
    }

    private HikariDataSource pool(PostgreSQLContainer<?> pg,int size) {
        var config = new HikariConfig();
        config.setJdbcUrl(pg.getJdbcUrl());
        config.setUsername(pg.getUsername());
        config.setPassword(pg.getPassword());
        config.setMaximumPoolSize(size);
        config.setMinimumIdle(size);
        config.setConnectionTimeout(3000);
        return new HikariDataSource(config);
    }

    private void verifyPoolRecovery(PostgreSQLContainer<?> pg) throws Exception {
        try (var data = pool(pg,1)) {
            data.setConnectionTimeout(500);
            try (var held = data.getConnection()) {
                held.setAutoCommit(false);
                try (var sql = held.createStatement()) {
                    sql.executeUpdate("UPDATE accounts SET balance=0 WHERE id=2");
                }
                org.assertj.core.api.Assertions.assertThatThrownBy(data::getConnection)
                        .isInstanceOf(SQLTransientConnectionException.class);
            }
            try (var reused = data.getConnection(); var stmt = reused.createStatement();
                 var rows = stmt.executeQuery("SELECT balance FROM accounts WHERE id=2")) {
                assertThat(reused.getAutoCommit()).isTrue();
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isEqualTo(100000);
                assertThat(data.getHikariPoolMXBean().getTotalConnections()).isOne();
            }
        }
    }

    private void comparePools(PostgreSQLContainer<?> pg) throws Exception {
        try (var ten=pool(pg,10); var four=pool(pg,4); var six=pool(pg,6);
             var clients=Executors.newFixedThreadPool(CLIENTS)) {
            var pools=List.of(ten,four,six);
            for (int round=-2;round<6;round++) {
                for (int p=0;p<pools.size();p++) {
                    var pool=pools.get(Math.floorMod(p+round,pools.size()));
                    for (boolean hot:new boolean[]{false,true}) {
                        for (int i=0;i<2;i++) trial(pool,clients,hot,(round+i)%2==0,round);
                    }
                }
            }
        }
    }

    private void trial(HikariDataSource pool,ExecutorService clients,boolean hot,boolean pair,int round)
            throws Exception {
        int loops = round<0 ? 30 : 50;
        long[] total = new long[CLIENTS*loops], wait = new long[total.length];
        long[] clock = new long[1];
        var gate = new CyclicBarrier(CLIENTS+1,() -> clock[0]=System.nanoTime());
        List<Future<Void>> tasks = new ArrayList<>();
        for (int i=0;i<CLIENTS;i++) {
            final int client = i;
            tasks.add(clients.submit(() -> {
                gate.await(10,TimeUnit.SECONDS);
                for (int k=0;k<loops;k++) {
                    int pos=client*loops+k;
                    long start=System.nanoTime();
                    try (var c=pool.getConnection()) {
                        wait[pos]=System.nanoTime()-start;
                        c.setAutoCommit(false);
                        int low=hot ? 1 : client*2+1;
                        int high=client*2+2;
                        try (var ps=c.prepareStatement(pair ? PAIR : ONE)) {
                            ps.setInt(1,low);
                            if (pair) ps.setInt(2,high);
                            try (var rows=ps.executeQuery()) {
                                if (!rows.next() || rows.getInt("id")!=low) throw new AssertionError();
                                if (pair && (!rows.next() || rows.getInt("id")!=high)) throw new AssertionError();
                            }
                            if (!pair) {
                                ps.setInt(1,high);
                                try (var rows=ps.executeQuery()) {
                                    if (!rows.next() || rows.getInt("id")!=high) throw new AssertionError();
                                }
                            }
                        }
                        c.commit();
                    }
                    total[pos]=System.nanoTime()-start;
                }
                return null;
            }));
        }
        gate.await(10,TimeUnit.SECONDS);
        for (var task:tasks) task.get(30,TimeUnit.SECONDS);
        long elapsed=System.nanoTime()-clock[0];
        if (round<0) return;
        Arrays.sort(total);
        Arrays.sort(wait);
        System.out.printf(Locale.ROOT,
                "DB5 pool=%d hot=%s pair=%s round=%d n=%d ops_s=%.1f p50_ms=%.3f p95_ms=%.3f wait95_ms=%.3f%n",
                pool.getMaximumPoolSize(),hot,pair,round,total.length,total.length*1e9/elapsed,
                total[total.length/2-1]/1e6,total[total.length*95/100-1]/1e6,wait[wait.length*95/100-1]/1e6);
    }
}

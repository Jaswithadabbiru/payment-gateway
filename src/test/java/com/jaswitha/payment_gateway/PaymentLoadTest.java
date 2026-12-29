package com.jaswitha.payment_gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jaswitha.payment_gateway.security.TokenStore;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:tc:postgresql:15-alpine:///load_benchmark",
        "payments.scheduler=true", "server.address=127.0.0.1" })
@ActiveProfiles("test")
class PaymentLoadTest {
    private static final String IMAGE = "grafana/k6:0.54.0";
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired DataSource source;
    @Autowired TokenStore tokens;
    @Autowired ObjectMapper json;

    @Test
    void exerciseGateway() throws Exception {
        var pool = source.unwrap(HikariDataSource.class);
        assertThat(pool.getJdbcUrl()).startsWith("jdbc:tc:postgresql:");
        assertThat(number("SELECT count(*) FROM accounts")).isZero();
        System.out.printf("LOAD6 environment image=%s pool=%d cpus=%d postgres=%s%n",
                IMAGE,pool.getMaximumPoolSize(),Runtime.getRuntime().availableProcessors(),
                db.queryForObject("SHOW server_version",String.class));
        stage("warmup",4,4,0,64);
        stage("quota",1,0,0,1);
        if (Boolean.parseBoolean(System.getProperty("payments.load.capacity","false"))) {
            stage("baseline",4,10,0,512);
            stage("hold200",64,60,200,512);
            stage("hold400",64,60,400,768);
            stage("rate600",64,12,600,512);
            stage("rate800",64,12,800,512);
            System.out.println("LOAD6 capacity suite verified");
            return;
        }
        if (!Boolean.parseBoolean(System.getProperty("payments.load.full","false"))) {
            stage("smoke",4,6,0,256);
            return;
        }
        stage("single",1,10,0,256);
        stage("independent",4,12,0,512);
        stage("parallel",16,12,0,512);
        stage("merchant",16,12,0,512);
        stage("retry",16,12,0,512);
        stage("stress64",64,12,0,512);
        stage("stress128",128,12,0,512);
        stage("rate50",64,12,50,256);
        stage("rate100",64,12,100,256);
        stage("rate200",64,12,200,256);
        stage("rate400",64,12,400,256);
        stage("spike",128,6,1000,512);
        stage("recovery",4,12,0,512);
        stage("sustained",64,60,100,512);
        System.out.println("LOAD6 full suite verified");
    }

    private void stage(String name,int vus,int seconds,int rate,int customers) throws Exception {
        ObjectNode config = json.createObjectNode().put("name",name).put("port",port)
                .put("vus",vus).put("seconds",seconds).put("rate",rate);
        var profiles = config.putArray("customers");
        long merchant = TestCustomer.seed(db,tokens).account(db,0);
        for (int i=0;i<customers;i++) {
            var customer = TestCustomer.seed(db,tokens);
            long sender = db.queryForObject("""
                    INSERT INTO accounts(name,currency,balance,version,owner_id)
                    VALUES ('sender','INR',10000,0,?) RETURNING id
                    """,Long.class,customer.id());
            long recipient = name.equals("merchant") ? merchant : customer.account(db,0);
            profiles.addObject().put("from",sender).put("to",recipient)
                    .put("auth",customer.headers().getFirst("Authorization"));
        }
        long prior = number("SELECT count(*) FROM transfer_requests");
        var pool = source.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        var maxActive = new AtomicInteger();
        var maxWaiting = new AtomicInteger();
        var samples = new AtomicInteger();
        var full = new AtomicInteger();
        ObjectNode r;
        try (var monitor = Executors.newSingleThreadScheduledExecutor()) {
            monitor.scheduleAtFixedRate(() -> {
                int active=pool.getActiveConnections();
                maxActive.accumulateAndGet(active,Math::max);
                maxWaiting.accumulateAndGet(pool.getThreadsAwaitingConnection(),Math::max);
                samples.incrementAndGet();
                if (pool.getIdleConnections()==0) full.incrementAndGet();
            },0,50,TimeUnit.MILLISECONDS);
            try {
                r = runK6(config);
            } finally {
                monitor.shutdownNow();
            }
        }
        r.put("maxActive",maxActive.get()).put("maxWaiting",maxWaiting.get())
                .put("samples",samples.get()).put("noIdleSamples",full.get());
        System.out.println("LOAD6 client "+r);
        assertThat(r.required("name").asText()).isEqualTo(name);
        long completed = r.required("completed").asLong();
        long started = r.required("started").asLong();
        assertThat(started).isPositive().isEqualTo(r.required("iterations").asLong());
        assertThat(r.required("errors").asLong()).isZero();
        assertThat(r.required("limited").asLong()).isEqualTo(name.equals("quota") ? 5L : 0L);
        assertThat(completed).isPositive().isEqualTo(started-r.get("limited").asLong());
        assertThat(r.get("immediate").asLong()+r.get("pending").asLong()).isEqualTo(completed);
        assertThat(r.get("replays").asLong()).isEqualTo(name.equals("retry") ? (started+4)/5 : 0L);
        assertThat(r.required("dropped").asLong()).isNotNegative();
        if (rate>0) {
            assertThat(started+r.get("dropped").asLong()).isBetween((long) rate*seconds-2, (long) rate*seconds+2);
        }
        long current = number("SELECT count(*) FROM transfer_requests");
        assertThat(current-prior).isEqualTo(completed);
        assertThat(db.queryForObject("""
                SELECT count(*) FROM transfer_requests WHERE idempotency_key LIKE ? AND status='SUCCEEDED'
                """,Long.class,name+"-%")).isEqualTo(completed);
        assertThat(db.queryForObject("""
                SELECT count(*) FROM transfer_requests WHERE idempotency_key LIKE ?
                AND (amount<>1 OR sender_id=receiver_id)
                """,Long.class,name+"-%")).isZero();
        assertThat(number("SELECT count(*) FROM simulated_bank WHERE outcome='ACCEPTED'")).isEqualTo(current);
        assertThat(number("SELECT count(*) FROM transactions")).isEqualTo(2*current);
        assertThat(number("SELECT count(*) FROM payment_outbox")).isZero();
        assertThat(number("SELECT count(*) FROM payment_exceptions")).isZero();
        assertThat(number("""
                WITH flows AS (
                    SELECT account_id, sum(CASE WHEN type='DEBIT' THEN -amount ELSE amount END) AS net
                    FROM transactions GROUP BY account_id
                )
                SELECT count(*) FROM accounts a LEFT JOIN flows f ON a.id=f.account_id
                WHERE held<>0 OR incoming<>0 OR balance<0 OR
                      balance <> (CASE WHEN a.name='sender' THEN 10000 ELSE 0 END)+coalesce(net,0)
                """)).isZero();
        double elapsed = r.required("elapsedMs").asDouble();
        assertThat(elapsed).isPositive();
        r.put("customers",customers);
        r.put("verifiedSettlements",current-prior).put("tps",1000.0*completed/elapsed);
        System.out.println("LOAD6 verified "+r);
    }

    private long number(String sql) { return db.queryForObject(sql,Long.class); }

    private ObjectNode runK6(ObjectNode config) throws Exception {
        String script = Files.readString(Path.of("load-test.js"))
                .replace("__FIXTURE__",json.writeValueAsString(config));
        Path log = Files.createTempFile("k6-run-",".txt");
        var process = new ProcessBuilder("docker","run","--rm","-i","--network","host",IMAGE,
                "run","--quiet","--no-usage-report","-")
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            try (var stdin=process.getOutputStream()) {
                stdin.write(script.getBytes(StandardCharsets.UTF_8));
            }
            if (!process.waitFor(180,TimeUnit.SECONDS)) throw new AssertionError("k6 timed out");
            var lines = Files.readAllLines(log);
            if (process.exitValue()!=0) {
                lines.stream().filter(line -> line.length()<500 && !line.contains("Bearer"))
                        .limit(10).forEach(System.out::println);
                throw new AssertionError("k6 exit "+process.exitValue());
            }
            String result = lines.stream().filter(s -> s.startsWith("K6_RESULT ")).findFirst().orElseThrow();
            return (ObjectNode)json.readTree(result.substring("K6_RESULT ".length()));
        } finally {
            process.destroyForcibly();
            Files.deleteIfExists(log);
        }
    }
}

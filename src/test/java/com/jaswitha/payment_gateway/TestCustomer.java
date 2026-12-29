package com.jaswitha.payment_gateway;

import com.jaswitha.payment_gateway.security.TokenStore;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;

record TestCustomer(long id, HttpHeaders headers) {
    static TestCustomer seed(JdbcTemplate db, TokenStore tokens) {
        long id = db.queryForObject("""
                INSERT INTO gateway_users(username,password_hash) VALUES (?, 'fixture') RETURNING id
                """, Long.class, UUID.randomUUID().toString());
        var headers = new HttpHeaders();
        headers.setBearerAuth(tokens.issue(id));
        return new TestCustomer(id, headers);
    }

    long account(JdbcTemplate db, int balance) {
        return db.queryForObject("""
                INSERT INTO accounts(name,currency,balance,version,owner_id)
                VALUES ('fixture','INR',?,0,?) RETURNING id
                """, Long.class, balance, id);
    }
}

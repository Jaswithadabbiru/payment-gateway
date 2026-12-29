package com.jaswitha.payment_gateway.repository;

import com.jaswitha.payment_gateway.exception.IdempotencyConflictException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;

@Repository
@RequiredArgsConstructor
public class TransferClaimRepository {
    private final JdbcTemplate jdbc;

    /** True for the owner, false for a committed identical retry. Shares the JPA transaction. */
    public boolean claim(long owner, String key, Long sender, Long receiver, BigDecimal amount) {
        int inserted = jdbc.update("""
                INSERT INTO transfer_requests (owner_id, idempotency_key, sender_id, receiver_id, amount)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (owner_id, idempotency_key) DO NOTHING
                """, owner, key, sender, receiver, amount);
        if (inserted == 1) {
            return true;
        }

        // A separate READ COMMITTED statement sees the winner after the insert waited.
        Boolean matches = jdbc.queryForObject("""
                SELECT sender_id = ? AND receiver_id = ? AND amount = ?
                FROM transfer_requests WHERE owner_id = ? AND idempotency_key = ?
                """, Boolean.class, sender, receiver, amount, owner, key);
        if (!Boolean.TRUE.equals(matches)) {
            throw new IdempotencyConflictException();
        }
        return false;
    }
}

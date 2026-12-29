package com.jaswitha.payment_gateway.repository;

import com.jaswitha.payment_gateway.exception.IdempotencyConflictException;
import com.jaswitha.payment_gateway.service.PaymentStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class TransferClaimRepository {
    private final JdbcTemplate jdbc;

    public record Claim(PaymentStatus payment, boolean fresh) {}

    /** Shares the JPA transaction. Avoid a separate status read for both new and replayed requests. */
    public Claim claim(long owner, String key, Long sender, Long receiver, BigDecimal amount) {
        var inserted = jdbc.query("""
                INSERT INTO transfer_requests (owner_id,idempotency_key,sender_id,receiver_id,amount)
                VALUES (?,?,?,?,?) ON CONFLICT (owner_id,idempotency_key) DO NOTHING
                RETURNING payment_id,status
                """, (rs,i) -> new PaymentStatus(rs.getObject(1,UUID.class),rs.getString(2)),
                owner,key,sender,receiver,amount);
        if (!inserted.isEmpty()) return new Claim(inserted.getFirst(),true);

        // A new READ COMMITTED statement sees the winner even if the insert had to wait.
        var prior = jdbc.query("""
                SELECT payment_id,status FROM transfer_requests WHERE owner_id=? AND idempotency_key=?
                  AND sender_id=? AND receiver_id=? AND amount=?
                """, (rs,i) -> new PaymentStatus(rs.getObject(1,UUID.class),rs.getString(2)),
                owner,key,sender,receiver,amount);
        if (prior.isEmpty()) throw new IdempotencyConflictException();
        return new Claim(prior.getFirst(),false);
    }
}

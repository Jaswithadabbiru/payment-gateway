package com.jaswitha.payment_gateway.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/** Local provider simulator. One immutable bank decision per payment ID. */
@Service
@RequiredArgsConstructor
public class ExternalBankService {
    public enum Outcome { ACCEPTED, DECLINED, ABSENT, UNKNOWN }
    public record Order(UUID id, long sender, long receiver, BigDecimal amount, String currency) {}

    private final JdbcTemplate db;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome submit(Order order) {
        db.update("""
                INSERT INTO simulated_bank(payment_id,sender_id,receiver_id,amount,currency,outcome)
                VALUES (?,?,?,?,?,'ACCEPTED') ON CONFLICT (payment_id) DO NOTHING
                """, order.id(), order.sender(), order.receiver(), order.amount(), order.currency());
        return lookup(order);
    }

    public Outcome lookup(Order order) {
        return db.query("""
                SELECT CASE WHEN sender_id=? AND receiver_id=? AND amount=? AND currency=?
                    THEN outcome ELSE 'UNKNOWN' END FROM simulated_bank WHERE payment_id=?
                """, (rs, i) -> Outcome.valueOf(rs.getString(1)),
                order.sender(), order.receiver(), order.amount(), order.currency(), order.id())
                .stream().findFirst().orElse(Outcome.ABSENT);
    }
}

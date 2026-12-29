package com.jaswitha.payment_gateway.service;

import com.jaswitha.payment_gateway.entity.Transaction;
import com.jaswitha.payment_gateway.repository.AccountRepository;
import com.jaswitha.payment_gateway.repository.TransactionRepository;
import com.jaswitha.payment_gateway.service.ExternalBankService.Order;
import com.jaswitha.payment_gateway.service.ExternalBankService.Outcome;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentWorker {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ExternalBankService bank;
    private final AccountRepository accounts;
    private final TransactionRepository ledger;
    private static final int MAX_ATTEMPTS = 5;

    private record Job(Order order, UUID lease, int attempt, long owner, String key) {}

    public void sweep() {
        var ids = db.queryForList("""
                SELECT payment_id FROM payment_outbox WHERE due_at <= now() ORDER BY due_at LIMIT 32
                """, UUID.class);
        for (UUID id : ids) {
            try {
                dispatch(id);
            } catch (RuntimeException e) {
                log.error("Payment {} deferred after {}", id, e.getClass().getSimpleName());
            }
        }
    }

    public void dispatch(UUID id) {
        // One atomic lease. A crashed worker loses ownership after 30 seconds.
        var job = db.query("""
                UPDATE payment_outbox o SET attempts=attempts+1,lease=gen_random_uuid(),
                    due_at=now()+interval '30 seconds'
                FROM transfer_requests r JOIN accounts a ON a.id=r.sender_id
                WHERE o.payment_id=? AND r.payment_id=o.payment_id AND o.due_at<=now()
                RETURNING r.sender_id,r.receiver_id,r.amount,a.currency,o.lease,o.attempts,
                          r.owner_id,r.idempotency_key
                """, (rs,i) -> new Job(new Order(id,rs.getLong(1),rs.getLong(2),
                        rs.getBigDecimal(3),rs.getString(4)),rs.getObject(5,UUID.class),
                        rs.getInt(6),rs.getLong(7),rs.getString(8)),id).stream().findFirst();
        if (job.isEmpty()) return;
        Job j = job.get();
        Outcome outcome;
        try {
            // After any uncertain attempt, consult the provider before submitting again.
            outcome = j.attempt() == 1 ? Outcome.ABSENT : bank.lookup(j.order());
            if (outcome == Outcome.ABSENT && j.attempt() <= MAX_ATTEMPTS) {
                outcome = bank.submit(j.order());
            }
        } catch (RuntimeException e) {
            outcome = Outcome.UNKNOWN;
        }
        Outcome decision = outcome;
        tx.executeWithoutResult(ignored -> finish(j, decision));
    }

    private void finish(Job j, Outcome outcome) {
        Order order = j.order();
        // Fencing prevents a stale worker overwriting a newer decision.
        if (db.queryForList("""
                SELECT 1 FROM payment_outbox WHERE payment_id=? AND lease=? FOR UPDATE
                """, Integer.class,order.id(),j.lease()).isEmpty()) return;
        if (outcome != Outcome.ACCEPTED && outcome != Outcome.DECLINED) {
            boolean review = j.attempt() >= MAX_ATTEMPTS;
            int delay = review ? 300 : 1 << j.attempt();
            db.update("""
                    UPDATE payment_outbox SET lease=NULL,due_at=now()+make_interval(secs => ?),
                    last_error='UNCONFIRMED' WHERE payment_id=?
                    """,delay,order.id());
            if (review) changeStatus(order.id(),"REVIEW");
            return;
        }

        var low = accounts.findLockedById(Math.min(order.sender(), order.receiver())).orElseThrow();
        var high = accounts.findLockedById(Math.max(order.sender(), order.receiver())).orElseThrow();
        var sender = order.sender() < order.receiver() ? low : high;
        var receiver = order.sender() < order.receiver() ? high : low;
        sender.setHeld(sender.getHeld().subtract(order.amount()));
        receiver.setIncoming(receiver.getIncoming().subtract(order.amount()));
        if (outcome == Outcome.ACCEPTED) {
            sender.setBalance(sender.getBalance().subtract(order.amount()));
            receiver.setBalance(receiver.getBalance().add(order.amount()));
            leg(j, order.sender(), "DEBIT");
            leg(j, order.receiver(), "CREDIT");
            changeStatus(order.id(),"SUCCEEDED");
        } else {
            changeStatus(order.id(),"DECLINED");
        }
        db.update("DELETE FROM payment_outbox WHERE payment_id=?",order.id());
    }

    private void changeStatus(UUID id, String state) {
        db.update("UPDATE transfer_requests SET status=?,updated_at=now() WHERE payment_id=?",state,id);
    }

    private void leg(Job j, long account, String type) {
        ledger.save(Transaction.builder().accountId(account).requestOwnerId(j.owner())
                .amount(j.order().amount()).type(type).timestamp(LocalDateTime.now())
                .idempotencyKey(j.key()).build());
    }
}

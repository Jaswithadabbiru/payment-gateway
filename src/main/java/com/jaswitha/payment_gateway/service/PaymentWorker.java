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
import java.util.concurrent.ThreadLocalRandom;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentWorker {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ProviderGuard guard;
    private final AccountRepository accounts;
    private final TransactionRepository ledger;
    private static final int MAX_ATTEMPTS = 5;

    private record Job(Order order, UUID lease, int attempt, long owner, String key, boolean review) {}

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
                          r.owner_id,r.idempotency_key,r.status='REVIEW'
                """, (rs,i) -> new Job(new Order(id,rs.getLong(1),rs.getLong(2),
                        rs.getBigDecimal(3),rs.getString(4)),rs.getObject(5,UUID.class),
                        rs.getInt(6),rs.getLong(7),rs.getString(8),rs.getBoolean(9)),id).stream().findFirst();
        if (job.isEmpty()) return;
        Job j = job.get();
        var result = guard.execute(j.order(), j.review() || j.attempt() > 1,
                !j.review() && j.attempt() <= MAX_ATTEMPTS);
        tx.executeWithoutResult(ignored -> finish(j, result));
    }

    static int retryDelayMs(int attempt) {
        int ceiling = 1000 << Math.clamp(attempt, 1, MAX_ATTEMPTS);
        return ThreadLocalRandom.current().nextInt(ceiling / 2, ceiling + 1);
    }

    private void finish(Job j, ProviderGuard.Result result) {
        Outcome outcome = result.outcome();
        Order order = j.order();
        // Fencing prevents a stale worker overwriting a newer decision.
        if (db.queryForList("""
                SELECT 1 FROM payment_outbox WHERE payment_id=? AND lease=? FOR UPDATE
                """, Integer.class,order.id(),j.lease()).isEmpty()) return;
        if (outcome != Outcome.ACCEPTED && outcome != Outcome.DECLINED) {
            // No provider call was started on local rejection. Preserve the submission budget.
            int attempts = result.deferred() ? j.attempt() - 1 : j.attempt();
            boolean review = j.review() || attempts >= MAX_ATTEMPTS
                    || result.reason() == ProviderGuard.Reason.INVALID
                    || result.reason() == ProviderGuard.Reason.UNRESOLVED;
            int delay = review ? 300_000 : retryDelayMs(attempts);
            db.update("""
                    UPDATE payment_outbox SET lease=NULL,due_at=now()+? * interval '1 millisecond',
                    last_error=?, attempts=? WHERE payment_id=?
                    """,delay,result.reason().name(),attempts,order.id());
            if (review) changeStatus(order.id(),"REVIEW");
            return;
        }

        var pair = accounts.lockPair(order.sender(), order.receiver());
        if (pair.size() != 2) throw new IllegalStateException("Missing settlement account");
        var low = pair.getFirst();
        var high = pair.getLast();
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

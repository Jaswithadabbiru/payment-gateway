package com.jaswitha.payment_gateway.service;

import com.jaswitha.payment_gateway.entity.Account;
import java.util.UUID;
import java.util.List;
import java.time.LocalDateTime;
import com.jaswitha.payment_gateway.exception.AccountNotFoundException;
import com.jaswitha.payment_gateway.exception.InsufficientBalanceException;
import com.jaswitha.payment_gateway.repository.AccountRepository;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jaswitha.payment_gateway.repository.TransferClaimRepository;
import org.springframework.transaction.annotation.Isolation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import com.jaswitha.payment_gateway.security.CurrentUser;

@Service
@RequiredArgsConstructor
public class AccountService {

    private final CurrentUser user;
    private final AccountRepository accountRepository;
    private final JdbcTemplate db;
    private final TransferClaimRepository claims;


    @Transactional
    public Account createAccount(String name, String currency) {
        if (name == null || name.isBlank() || name.length() > 255
                || currency == null || !currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("Invalid account");
        }
        Account account = Account.builder()
                .name(name)
                .ownerId(user.id())
                .balance(BigDecimal.ZERO)
                .currency(currency)
                .build();

        return accountRepository.save(account);
    }

    public Account getAccount(Long id) {
        return accountRepository.findByIdAndOwnerId(id, user.id())
                .orElseThrow(() -> new AccountNotFoundException("Account not found"));
    }

    static boolean fitsMoney(BigDecimal value) {
        return value != null && value.scale() <= 4 && (long) value.precision() - value.scale() <= 15;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PaymentStatus transfer(Long fromId, Long toId, BigDecimal amount, String key) {
        if (key == null || key.isBlank() || key.length() > 255 || key.indexOf(0) >= 0
                || fromId == null || toId == null || fromId <= 0 || toId <= 0 || fromId.equals(toId)
                || !fitsMoney(amount) || amount.signum() <= 0) {
            throw new IllegalArgumentException("Invalid transfer");
        }
        long owner = user.id();
        // Authorize even replay requests before touching the key namespace.
        if (!accountRepository.existsByIdAndOwnerId(fromId, owner)) {
            throw new AccountNotFoundException("Account not found");
        }
        var claim = claims.claim(owner, key, fromId, toId, amount);
        if (!claim.fresh()) return claim.payment();

        var pair = accountRepository.lockPair(fromId,toId);
        if (pair.size() != 2) throw new AccountNotFoundException("Account not found");
        Account low = pair.getFirst();
        Account high = pair.getLast();
        Account sender = fromId < toId ? low : high;
        Account receiver = fromId < toId ? high : low;
        if (sender.getOwnerId() != owner || receiver.getOwnerId() == 0L) {
            throw new AccountNotFoundException("Account not found");
        }
        if (!sender.getCurrency().equals(receiver.getCurrency())) {
            throw new IllegalArgumentException("Currency mismatch");
        }
        if (sender.getBalance().subtract(sender.getHeld()).compareTo(amount) < 0) {
            throw new InsufficientBalanceException("Insufficient balance");
        }
        BigDecimal credited = receiver.getBalance().add(receiver.getIncoming()).add(amount);
        if (!fitsMoney(credited)) {
            throw new IllegalArgumentException("Balance exceeds limit");
        }

        sender.setHeld(sender.getHeld().add(amount));
        receiver.setIncoming(receiver.getIncoming().add(amount));
        var payment = claim.payment();
        db.update("INSERT INTO payment_outbox(payment_id) VALUES (?)", payment.paymentId());
        return payment;
    }

    public PaymentStatus status(UUID id) {
        return db.query("SELECT status FROM transfer_requests WHERE payment_id=? AND owner_id=?",
                (rs,i) -> new PaymentStatus(id,rs.getString(1)),id,user.id()).stream().findFirst()
                .orElseThrow(() -> new AccountNotFoundException("Payment not found"));
    }

    public record Entry(long id, String type, BigDecimal amount, LocalDateTime timestamp) {}
    public record LedgerPage(List<Entry> entries, Long nextBefore) {}

    @Transactional(readOnly = true)
    public LedgerPage ledger(long accountId, long before) {
        if (before <= 0) throw new IllegalArgumentException();
        if (!accountRepository.existsByIdAndOwnerId(accountId,user.id())) {
            throw new AccountNotFoundException("Account not found");
        }
        var rows = db.query("""
                SELECT id,type,amount,timestamp FROM transactions
                WHERE account_id=? AND id<? ORDER BY id DESC LIMIT 51
                """, (rs,i) -> new Entry(rs.getLong(1),rs.getString(2),
                rs.getBigDecimal(3),rs.getObject(4,LocalDateTime.class)),accountId,before);
        if (rows.size() <= 50) return new LedgerPage(rows,null);
        return new LedgerPage(rows.subList(0,50),rows.get(49).id());
    }
}

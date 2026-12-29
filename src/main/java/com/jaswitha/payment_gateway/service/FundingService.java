package com.jaswitha.payment_gateway.service;

import com.jaswitha.payment_gateway.exception.AccountNotFoundException;
import com.jaswitha.payment_gateway.repository.AccountRepository;
import com.jaswitha.payment_gateway.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class FundingService {
    public record Credit(UUID reference, long accountId, BigDecimal amount, String currency) {}
    private final CurrentUser user;
    private final JdbcTemplate db;
    private final AccountRepository accounts;

    @Transactional
    public Credit redeem(UUID reference) {
        if (reference == null) throw new IllegalArgumentException();
        long owner = user.id();
        Credit receipt = db.query("""
                SELECT r.account_id,r.amount,r.currency FROM funding_receipts r
                JOIN accounts a ON a.id=r.account_id WHERE r.reference=? AND a.owner_id=?
                FOR UPDATE OF r
                """, (rs,i) -> new Credit(reference,rs.getLong(1),rs.getBigDecimal(2),rs.getString(3)),
                reference,owner).stream().findFirst()
                .orElseThrow(() -> new AccountNotFoundException("Receipt not found"));
        var account = accounts.findLockedById(receipt.accountId()).orElseThrow();
        if (account.getOwnerId() != owner || !account.getCurrency().equals(receipt.currency())) {
            throw new IllegalArgumentException();
        }
        int inserted = db.update("""
                INSERT INTO funding_credits(reference,account_id,amount,currency)
                VALUES (?,?,?,?) ON CONFLICT (reference) DO NOTHING
                """, reference,receipt.accountId(),receipt.amount(),receipt.currency());
        if (inserted == 1) {
            var credited = account.getBalance().add(receipt.amount());
            if (!AccountService.fitsMoney(credited.add(account.getIncoming()))) {
                throw new IllegalArgumentException();
            }
            account.setBalance(credited);
        }
        return receipt;
    }
}

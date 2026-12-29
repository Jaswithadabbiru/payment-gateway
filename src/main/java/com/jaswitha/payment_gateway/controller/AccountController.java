package com.jaswitha.payment_gateway.controller;

import com.jaswitha.payment_gateway.dto.PaymentRequest;
import com.jaswitha.payment_gateway.entity.Account;
import com.jaswitha.payment_gateway.service.*;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

@RestController
@RequestMapping("/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountService accountService;
    private final PaymentWorker worker;
    private final FundingService funding;

    public record Redemption(UUID reference) {}

    @PostMapping("/funding")
    public FundingService.Credit redeem(@RequestBody Redemption request) {
        return funding.redeem(request.reference());
    }

    @GetMapping("/payments/{id}")
    public PaymentStatus status(@PathVariable UUID id) {
        return accountService.status(id);
    }


    @PostMapping("/transfer")
    public ResponseEntity<PaymentStatus> transfer(@RequestBody PaymentRequest request) {

        var payment = accountService.transfer(
                request.getFromAccountId(),
                request.getToAccountId(),
                request.getAmount(),
                request.getIdempotencyKey()
        );

        // The reservation transaction has committed. A worker can recover if this process dies.
        if ("PENDING".equals(payment.status())) {
            worker.dispatch(payment.paymentId());
            payment = accountService.status(payment.paymentId());
        }
        return ResponseEntity.status(payment.httpStatus()).body(payment);
    }

    public record CreateAccountRequest(String name, String currency) {}
    public record AccountView(Long id, String name, BigDecimal balance, BigDecimal available, String currency) {
        static AccountView of(Account account) {
            return new AccountView(account.getId(), account.getName(), account.getBalance(),
                    account.getBalance().subtract(account.getHeld()), account.getCurrency());
        }
    }

    @PostMapping
    public ResponseEntity<AccountView> createAccount(@RequestBody CreateAccountRequest request) {
        return ResponseEntity.status(201).body(AccountView.of(
                accountService.createAccount(request.name(), request.currency())));
    }

    @GetMapping("/{id}/ledger")
    public AccountService.LedgerPage ledger(@PathVariable long id,
            @RequestParam(required = false) Long before) {
        return accountService.ledger(id, before == null ? Long.MAX_VALUE : before);
    }

    @GetMapping("/{id}")
    public AccountView account(@PathVariable Long id) {
        return AccountView.of(accountService.getAccount(id));
    }
}

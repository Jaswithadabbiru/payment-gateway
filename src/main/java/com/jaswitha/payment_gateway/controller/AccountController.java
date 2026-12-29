package com.jaswitha.payment_gateway.controller;

import com.jaswitha.payment_gateway.dto.PaymentRequest;
import com.jaswitha.payment_gateway.entity.Account;
import com.jaswitha.payment_gateway.service.AccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

@RestController
@RequestMapping("/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountService accountService;

    @PostMapping("/transfer")
    public ResponseEntity<String> transfer(@RequestBody PaymentRequest request) {

        accountService.transfer(
                request.getFromAccountId(),
                request.getToAccountId(),
                request.getAmount(),
                request.getIdempotencyKey()
        );

        return ResponseEntity.ok("Transfer successful");
    }

    public record CreateAccountRequest(String name, String currency) {}
    public record AccountView(Long id, String name, BigDecimal balance, String currency) {
        static AccountView of(Account account) {
            return new AccountView(account.getId(), account.getName(), account.getBalance(), account.getCurrency());
        }
    }

    @PostMapping
    public ResponseEntity<AccountView> createAccount(@RequestBody CreateAccountRequest request) {
        return ResponseEntity.status(201).body(AccountView.of(
                accountService.createAccount(request.name(), request.currency())));
    }

    @GetMapping("/{id}")
    public AccountView account(@PathVariable Long id) {
        return AccountView.of(accountService.getAccount(id));
    }
}

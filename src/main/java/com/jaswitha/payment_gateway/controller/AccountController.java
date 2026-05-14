package com.jaswitha.payment_gateway.controller;

import com.jaswitha.payment_gateway.dto.PaymentRequest;
import com.jaswitha.payment_gateway.entity.Account;
import com.jaswitha.payment_gateway.service.AccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;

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

    @PostMapping
    public ResponseEntity<Account> createAccount(
            @RequestBody Map<String, Object> request) {

        String name = (String) request.get("name");

        BigDecimal balance =
                new BigDecimal(request.get("balance").toString());

        String currency =
                (String) request.get("currency");

        Account account =
                accountService.createAccount(
                        name,
                        balance,
                        currency
                );

        return ResponseEntity.ok(account);
    }
}
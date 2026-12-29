package com.jaswitha.payment_gateway.service;

import com.jaswitha.payment_gateway.entity.Account;
import com.jaswitha.payment_gateway.exception.AccountNotFoundException;
import com.jaswitha.payment_gateway.exception.InsufficientBalanceException;
import com.jaswitha.payment_gateway.repository.AccountRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import com.jaswitha.payment_gateway.repository.TransferClaimRepository.Claim;
import java.util.UUID;

import com.jaswitha.payment_gateway.repository.TransferClaimRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private JdbcTemplate db;

    @Mock
    private TransferClaimRepository claims;

    @Mock
    private com.jaswitha.payment_gateway.security.CurrentUser user;

    @InjectMocks
    private AccountService accountService;

    private Account sender;
    private Account receiver;
    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void setup() {
        when(user.id()).thenReturn(11L);
        when(accountRepository.existsByIdAndOwnerId(1L, 11L)).thenReturn(true);
        sender = Account.builder()
                .ownerId(11L).id(1L)
                .name("Alice")
                .balance(new BigDecimal("1000"))
                .currency("INR")
                .build();

        receiver = Account.builder()
                .ownerId(22L).id(2L)
                .name("Bob")
                .balance(new BigDecimal("500"))
                .currency("INR")
                .build();
    }

    @Test
    void shouldReserveAndEnqueueBeforeSettlement() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(new Claim(new PaymentStatus(id,"PENDING"),true));
        when(accountRepository.lockPair(1L,2L)).thenReturn(List.of(sender,receiver));

        accountService.transfer(1L, 2L,
                new BigDecimal("100"),
                "key-success");

        assertEquals(new BigDecimal("100"), sender.getHeld());
        assertEquals(new BigDecimal("100"), receiver.getIncoming());

        verify(db).update(contains("INSERT INTO payment_outbox"), eq(id));
    }

    @Test
    void shouldThrowInsufficientBalance() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(new Claim(new PaymentStatus(id,"PENDING"),true));
        when(accountRepository.lockPair(1L,2L)).thenReturn(List.of(sender,receiver));

        assertThrows(InsufficientBalanceException.class, () ->
                accountService.transfer(1L, 2L,
                        new BigDecimal("2000"),
                        "key-balance"));
    }

    @Test
    void shouldThrowAccountNotFound() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(new Claim(new PaymentStatus(id,"PENDING"),true));
        when(accountRepository.lockPair(1L,2L)).thenReturn(List.of());

        assertThrows(AccountNotFoundException.class, () ->
                accountService.transfer(1L, 2L,
                        new BigDecimal("100"),
                        "key-notfound"));
    }

    @Test
    void shouldThrowCurrencyMismatch() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(new Claim(new PaymentStatus(id,"PENDING"),true));

        receiver.setCurrency("USD");

        when(accountRepository.lockPair(1L,2L)).thenReturn(List.of(sender,receiver));

        assertThrows(RuntimeException.class, () ->
                accountService.transfer(1L, 2L,
                        new BigDecimal("100"),
                        "key-currency"));
    }

    @Test
    void replayReturnsOriginalPaymentWithoutReservingAgain() {
        var prior = new PaymentStatus(UUID.randomUUID(), "DECLINED");
        when(claims.claim(11L,"retry",1L,2L,BigDecimal.ONE)).thenReturn(new Claim(prior,false));
        assertEquals(prior, accountService.transfer(1L,2L,BigDecimal.ONE,"retry"));
        verify(accountRepository, never()).lockPair(anyLong(),anyLong());
    }
}

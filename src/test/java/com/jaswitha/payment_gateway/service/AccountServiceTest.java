package com.jaswitha.payment_gateway.service;

import com.jaswitha.payment_gateway.entity.Account;
import com.jaswitha.payment_gateway.exception.AccountNotFoundException;
import com.jaswitha.payment_gateway.exception.InsufficientBalanceException;
import com.jaswitha.payment_gateway.repository.AccountRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.util.UUID;

import com.jaswitha.payment_gateway.repository.TransferClaimRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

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

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(true);

        when(accountRepository.findLockedById(1L)).thenReturn(Optional.of(sender));
        when(accountRepository.findLockedById(2L)).thenReturn(Optional.of(receiver));

        UUID id = UUID.randomUUID();
        when(db.queryForObject(anyString(), org.mockito.ArgumentMatchers.<RowMapper<PaymentStatus>>any(),
                eq(11L), eq("key-success"))).thenReturn(new PaymentStatus(id, "PENDING"));

        accountService.transfer(1L, 2L,
                new BigDecimal("100"),
                "key-success");

        assertEquals(new BigDecimal("100"), sender.getHeld());
        assertEquals(new BigDecimal("100"), receiver.getIncoming());

        verify(db).update(contains("INSERT INTO payment_outbox"), eq(id));
    }

    @Test
    void shouldThrowInsufficientBalance() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(true);

        when(accountRepository.findLockedById(1L)).thenReturn(Optional.of(sender));
        when(accountRepository.findLockedById(2L)).thenReturn(Optional.of(receiver));

        assertThrows(InsufficientBalanceException.class, () ->
                accountService.transfer(1L, 2L,
                        new BigDecimal("2000"),
                        "key-balance"));
    }

    @Test
    void shouldThrowAccountNotFound() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(true);

        when(accountRepository.findLockedById(1L)).thenReturn(Optional.empty());

        assertThrows(AccountNotFoundException.class, () ->
                accountService.transfer(1L, 2L,
                        new BigDecimal("100"),
                        "key-notfound"));
    }

    @Test
    void shouldThrowCurrencyMismatch() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(true);

        receiver.setCurrency("USD");

        when(accountRepository.findLockedById(1L)).thenReturn(Optional.of(sender));
        when(accountRepository.findLockedById(2L)).thenReturn(Optional.of(receiver));

        assertThrows(RuntimeException.class, () ->
                accountService.transfer(1L, 2L,
                        new BigDecimal("100"),
                        "key-currency"));
    }

    @Test
    void replayReturnsOriginalPaymentWithoutReservingAgain() {
        var prior = new PaymentStatus(UUID.randomUUID(), "DECLINED");
        when(db.queryForObject(anyString(), org.mockito.ArgumentMatchers.<RowMapper<PaymentStatus>>any(),
                eq(11L), eq("retry"))).thenReturn(prior);
        assertEquals(prior, accountService.transfer(1L,2L,BigDecimal.ONE,"retry"));
        verify(accountRepository, never()).findLockedById(anyLong());
    }
}

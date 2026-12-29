package com.jaswitha.payment_gateway.service;

import com.jaswitha.payment_gateway.entity.Account;
import com.jaswitha.payment_gateway.exception.AccountNotFoundException;
import com.jaswitha.payment_gateway.exception.InsufficientBalanceException;
import com.jaswitha.payment_gateway.repository.AccountRepository;
import com.jaswitha.payment_gateway.repository.TransactionRepository;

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
    private TransactionRepository transactionRepository;

    @Mock
    private ExternalBankService externalBankService;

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
    void shouldTransferSuccessfully() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(true);

        when(accountRepository.findLockedById(1L)).thenReturn(Optional.of(sender));
        when(accountRepository.findLockedById(2L)).thenReturn(Optional.of(receiver));

        doNothing().when(externalBankService).processPayment();

        accountService.transfer(1L, 2L,
                new BigDecimal("100"),
                "key-success");

        assertEquals(new BigDecimal("900"), sender.getBalance());
        assertEquals(new BigDecimal("600"), receiver.getBalance());

        verify(transactionRepository, times(2)).save(any());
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
    void shouldThrowWhenExternalFails() {

        when(claims.claim(anyLong(), anyString(), anyLong(), anyLong(), any())).thenReturn(true);

        when(accountRepository.findLockedById(1L)).thenReturn(Optional.of(sender));
        when(accountRepository.findLockedById(2L)).thenReturn(Optional.of(receiver));

        doThrow(new RuntimeException("External down"))
                .when(externalBankService).processPayment();

        assertThrows(RuntimeException.class, () ->
                accountService.transfer(1L, 2L,
                        new BigDecimal("100"),
                        "key-external"));
    }
}
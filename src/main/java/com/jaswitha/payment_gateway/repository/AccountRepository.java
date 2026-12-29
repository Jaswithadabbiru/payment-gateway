package com.jaswitha.payment_gateway.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import com.jaswitha.payment_gateway.entity.Account;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Account> findLockedById(Long id);
}
package com.jaswitha.payment_gateway.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import com.jaswitha.payment_gateway.entity.Account;

import org.springframework.data.jpa.repository.Query;
import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {
    @Query(value = "select * from accounts where id = ?1 for no key update", nativeQuery = true)
    Optional<Account> findLockedById(Long id);

    boolean existsByIdAndOwnerId(Long id, Long ownerId);
    Optional<Account> findByIdAndOwnerId(Long id, Long ownerId);
}
package com.jaswitha.payment_gateway.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import com.jaswitha.payment_gateway.entity.Account;

import org.springframework.data.jpa.repository.Query;
import java.util.List;
import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {
    @Query(value = "select * from accounts where id = ?1 for no key update", nativeQuery = true)
    Optional<Account> findLockedById(Long id);

    // Same lock order for both payment directions. NO KEY UPDATE permits FK key-share checks.
    @Query(value = "SELECT * FROM accounts WHERE id IN (?1,?2) ORDER BY id FOR NO KEY UPDATE", nativeQuery = true)
    List<Account> lockPair(long first, long second);

    boolean existsByIdAndOwnerId(Long id, Long ownerId);
    Optional<Account> findByIdAndOwnerId(Long id, Long ownerId);
}
package com.jaswitha.payment_gateway.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

@Entity
@Table(name = "accounts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private Long ownerId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal balance;

    @Builder.Default
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal held = BigDecimal.ZERO;

    @Builder.Default
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal incoming = BigDecimal.ZERO;

    @Column(nullable = false)
    private String currency;

    @Version
    private Long version;
}
package com.jaswitha.payment_gateway.security;

import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.password.*;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new Pbkdf2PasswordEncoder("", 16, 600_000,
                Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, TokenStore tokens) throws Exception {
        // Authentication is exclusively by Authorization header. No cookies or HTTP Basic.
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(r -> r
                        .requestMatchers(HttpMethod.POST, "/auth/register", "/auth/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/auth/logout", "/accounts", "/accounts/transfer", "/accounts/funding")
                            .hasAuthority("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/accounts/{id}", "/accounts/payments/{id}", "/accounts/{id}/ledger").hasAuthority("CUSTOMER")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.opaqueToken(t -> t.introspector(tokens)))
                .build();
    }
}

package com.jaswitha.payment_gateway.security;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.server.resource.introspection.*;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class TokenStore implements OpaqueTokenIntrospector {
    private final JdbcTemplate db;
    private final SecureRandom random = new SecureRandom();

    private static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public String issue(long userId) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        db.update("""
                INSERT INTO access_tokens(digest, user_id, expires_at)
                VALUES (?, ?, now() + interval '15 minutes')
                """, digest(token), userId);
        return token;
    }

    public void revoke(String token) {
        db.update("DELETE FROM access_tokens WHERE digest=?", digest(token));
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        var ids = db.queryForList("""
                SELECT u.id FROM access_tokens t JOIN gateway_users u ON t.user_id=u.id
                WHERE t.digest=? AND t.expires_at > now() AND u.enabled
                """, Long.class, digest(token));
        if (ids.isEmpty()) {
            throw new BadOpaqueTokenException("Invalid or expired token");
        }
        String id = ids.get(0).toString();
        return new DefaultOAuth2AuthenticatedPrincipal(id, Map.of("sub", id),
                List.of(new SimpleGrantedAuthority("CUSTOMER")));
    }
}

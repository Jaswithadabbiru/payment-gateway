package com.jaswitha.payment_gateway.controller;

import com.jaswitha.payment_gateway.security.TokenStore;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.web.bind.annotation.*;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/auth")
public class AuthController {
    private final JdbcTemplate db;
    private final PasswordEncoder encoder;
    private final TokenStore tokens;
    private final String fallbackHash;

    public AuthController(JdbcTemplate db, PasswordEncoder encoder, TokenStore tokens) {
        this.db = db;
        this.encoder = encoder;
        this.tokens = tokens;
        fallbackHash = encoder.encode(UUID.randomUUID().toString());
    }

    public record Credentials(String username, String password) {
        public Credentials {
            if (username == null || !username.matches("[a-zA-Z0-9_.-]{3,64}")
                    || password == null || password.isBlank() || password.length() > 128
                    || password.codePointCount(0, password.length()) < 15) {
                throw new IllegalArgumentException();
            }
            username = username.toLowerCase(Locale.ROOT);
        }

        @Override public String toString() { return "Credentials[redacted]"; }
    }

    @PostMapping("/register")
    public ResponseEntity<Void> register(@RequestBody Credentials request) {
        int created = db.update("""
                INSERT INTO gateway_users(username, password_hash) VALUES (?, ?)
                ON CONFLICT (username) DO NOTHING
                """, request.username(), encoder.encode(request.password()));
        return ResponseEntity.status(created == 1 ? 201 : 409).build();
    }

    private record Login(long id, String hash) {}

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody Credentials request) {
        var users = db.query("SELECT id,password_hash FROM gateway_users WHERE username=? AND enabled",
                (rs, i) -> new Login(rs.getLong(1), rs.getString(2)), request.username());
        String hash = users.isEmpty() ? fallbackHash : users.get(0).hash();
        if (!encoder.matches(request.password(), hash) || users.isEmpty()) {
            return ResponseEntity.status(401).build();
        }
        return ResponseEntity.ok(Map.of("accessToken", tokens.issue(users.get(0).id())));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(BearerTokenAuthentication auth) {
        tokens.revoke(auth.getToken().getTokenValue());
        return ResponseEntity.noContent().build();
    }
}

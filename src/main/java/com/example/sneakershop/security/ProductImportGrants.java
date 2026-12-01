package com.example.sneakershop.security;

import com.example.sneakershop.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class ProductImportGrants {
    private static final Pattern BEARER = Pattern.compile("Bearer product-import\\.([0-9]{13})\\.[A-Za-z0-9_-]{43}");
    private final JdbcClient jdbc;
    private final UserRepository users;
    private final String storeAdminEmail;

    ProductImportGrants(JdbcClient jdbc, UserRepository users,
                        @Value("${checkout.admin.google-email}") String storeAdminEmail) {
        this.jdbc = jdbc;
        this.users = users;
        this.storeAdminEmail = storeAdminEmail;
    }

    void approve(String challenge, String pairingCode, long approvalDeadline, long userId) {
        long remaining = approvalDeadline - System.currentTimeMillis();
        if (remaining <= 0 || remaining > Duration.ofMinutes(5).toMillis()) {
            throw new ResponseStatusException(HttpStatus.GONE, "Start a new import from Terminal.");
        }
        String expectedCode = hash("sneakershop-import-code:" + challenge).substring(0, 8).toUpperCase(Locale.ROOT);
        if (!expectedCode.equals(pairingCode)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "The pairing code does not match.");
        }
        jdbc.sql("DELETE FROM product_import_grants WHERE expires_at <= now()").update();
        int inserted = jdbc.sql("""
                INSERT INTO product_import_grants (challenge, user_id, approval_deadline_ms, expires_at)
                VALUES (:challenge, :user, :deadline, now() + interval '15 minutes')
                ON CONFLICT (challenge) DO NOTHING
                """).param("challenge", challenge).param("user", userId).param("deadline", approvalDeadline).update();
        if (inserted == 0 && !jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM product_import_grants WHERE challenge = :challenge
                    AND user_id = :user AND approval_deadline_ms = :deadline AND expires_at > now())
                """).param("challenge", challenge).param("user", userId).param("deadline", approvalDeadline)
                .query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This import request was already approved.");
        }
    }

    boolean allows(String authorization) {
        if (authorization == null) return false;
        var bearer = BEARER.matcher(authorization);
        if (!bearer.matches()) return false;
        return jdbc.sql("""
                SELECT user_id FROM product_import_grants
                WHERE challenge = :challenge AND approval_deadline_ms = :deadline AND expires_at > now()
                """).param("challenge", hash(authorization.substring("Bearer ".length())))
                .param("deadline", Long.parseLong(bearer.group(1)))
                .query(Long.class).optional()
                .flatMap(users::findById)
                .filter(user -> SecurityConfig.storeAdminAllowed(user, storeAdminEmail))
                .isPresent();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}

package com.jh.knowledgeos.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jh.knowledgeos.domain.ApiKey;
import com.jh.knowledgeos.domain.User;
import com.jh.knowledgeos.exception.UnauthorizedException;
import com.jh.knowledgeos.mapper.AuthMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class OctopEmployeeIdentity {
    private final String issuer;
    private final String audience;
    private final String instance;
    private final String credential;
    private final RSAPublicKey key;
    private final Map<String, Long> links;
    private final JdbcTemplate jdbc;
    private final AuthMapper users;
    private final ApiKeyService keys;
    private final ExternalRateLimiter limiter;
    private final AtomicLong cleanedAt = new AtomicLong();

    public OctopEmployeeIdentity(
            @Value("${AKB_OCTOP_EMPLOYEE_ISSUER:}") String issuer,
            @Value("${AKB_OCTOP_EMPLOYEE_AUDIENCE:}") String audience,
            @Value("${AKB_OCTOP_EMPLOYEE_INSTANCE:}") String instance,
            @Value("${AKB_OCTOP_EMPLOYEE_KEY_CODE:}") String credential,
            @Value("${AKB_OCTOP_EMPLOYEE_PUBLIC_KEY_FILE:}") String pemFile,
            @Value("${AKB_OCTOP_EMPLOYEE_LINKS_FILE:}") String linksFile,
            JdbcTemplate jdbc, AuthMapper users, ApiKeyService keys, ExternalRateLimiter limiter,
            ObjectMapper mapper) {
        this.issuer = issuer;
        this.audience = audience;
        this.instance = instance;
        this.credential = credential;
        this.jdbc = jdbc;
        this.users = users;
        this.keys = keys;
        this.limiter = limiter;
        this.key = loadKey(pemFile);
        if (key == null) {
            links = Collections.emptyMap();
            return;
        }
        if (issuer.isEmpty() || audience.isEmpty() || instance.isEmpty() || instance.length() > 128
                || credential.isEmpty() || linksFile.isEmpty()) {
            throw new IllegalStateException("Incomplete Octop employee identity configuration");
        }
        try {
            links = Collections.unmodifiableMap(mapper.readValue(
                    Paths.get(linksFile).toFile(), new TypeReference<Map<String, Long>>() {}));
            if (links.entrySet().stream().anyMatch(entry -> !entry.getKey().matches("[1-9][0-9]{0,18}")
                    || entry.getValue() == null || entry.getValue() <= 0)
                    || new HashSet<Long>(links.values()).size() != links.size()) {
                throw new IllegalArgumentException("Invalid employee identity bindings");
            }
        } catch (Exception error) {
            throw new IllegalStateException("Could not load Octop employee identity bindings", error);
        }
    }

    private static RSAPublicKey loadKey(String file) {
        if (file.isEmpty()) {
            return null;
        }
        try {
            String pem = new String(Files.readAllBytes(Paths.get(file)), StandardCharsets.US_ASCII);
            String encoded = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s+", "");
            RSAPublicKey key = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(
                    new X509EncodedKeySpec(Base64.getDecoder().decode(encoded)));
            if (key.getModulus().bitLength() < 2048) {
                throw new IllegalArgumentException("RSA key too short");
            }
            return key;
        } catch (Exception error) {
            throw new IllegalStateException("Invalid Octop employee public key", error);
        }
    }

    public Context authenticate(String secret, String assertion) {
        if (key == null || secret == null || secret.length() > 256 || assertion == null || assertion.length() > 8192) {
            throw unauthorized();
        }
        ApiKey caller = keys.authenticate(secret);
        if (caller == null || !credential.equals(caller.getKeyCode())
                || !caller.scopeList().equals(Collections.singletonList(ApiKey.SCOPE_EMPLOYEE_READ))) {
            throw unauthorized();
        }
        limiter.check(caller);
        JWTClaimsSet claims = verify(assertion);
        Long userId = links.get(claims.getSubject());
        User user = userId == null ? null : users.getUserById(userId);
        if (user == null || !"ACTIVE".equals(user.getStatus())) {
            throw unauthorized();
        }
        long now = Instant.now().getEpochSecond();
        long last = cleanedAt.get();
        if (now - last >= 60 && cleanedAt.compareAndSet(last, now)) {
            jdbc.update("DELETE FROM t_octop_employee_assertion WHERE expires_at <= ?", now);
        }
        try {
            jdbc.update("INSERT INTO t_octop_employee_assertion(instance_id, jti, expires_at) VALUES (?, ?, ?)",
                    instance, claims.getJWTID(), claims.getExpirationTime().toInstant().getEpochSecond());
        } catch (DuplicateKeyException duplicate) {
            throw unauthorized();
        }
        return new Context(caller, user);
    }

    private JWTClaimsSet verify(String assertion) {
        try {
            SignedJWT jwt = SignedJWT.parse(assertion);
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
                    || !jwt.verify(new RSASSAVerifier(key))) {
                throw unauthorized();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date now = new Date(), expiry = claims.getExpirationTime(), issued = claims.getIssueTime();
            if (!issuer.equals(claims.getIssuer()) || !Collections.singletonList(audience).equals(claims.getAudience())
                    || !instance.equals(claims.getStringClaim("octop_instance_id"))
                    || claims.getSubject() == null || claims.getStringClaim("agent_id") == null
                    || claims.getStringClaim("agent_id").isEmpty()
                    || claims.getJWTID() == null || !claims.getJWTID().matches("[a-f0-9]{32}")
                    || expiry == null || issued == null || !expiry.after(now) || !expiry.after(issued)
                    || expiry.getTime() - issued.getTime() > 60_000
                    || issued.getTime() > now.getTime() + 5_000
                    || (claims.getNotBeforeTime() != null && claims.getNotBeforeTime().after(now))) {
                throw unauthorized();
            }
            return claims;
        } catch (java.text.ParseException | com.nimbusds.jose.JOSEException error) {
            throw unauthorized();
        }
    }

    private static UnauthorizedException unauthorized() {
        return new UnauthorizedException("Octop 员工身份无法验证");
    }

    public static final class Context {
        public final ApiKey credential;
        public final User user;

        private Context(ApiKey credential, User user) {
            this.credential = credential;
            this.user = user;
        }
    }
}

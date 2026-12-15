package com.jh.knowledgeos.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Validates signed employee assertions and resolves the linked AKB user. */
@Service
public class OctopEmployeeIdentity {
    private final Trust octop;
    private final Trust qwenpaw;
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
            @Value("${AKB_QWENPAW_EMPLOYEE_TRUST_FILE:}") String qwenpawTrustFile,
            JdbcTemplate jdbc, AuthMapper users, ApiKeyService keys, ExternalRateLimiter limiter,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.users = users;
        this.keys = keys;
        this.limiter = limiter;
        octop = pemFile.isEmpty() ? null : new Trust(issuer, audience, instance, credential, pemFile,
                linksFile, "octop_instance_id", "[1-9][0-9]{0,18}", mapper);
        qwenpaw = loadQwenpaw(qwenpawTrustFile, mapper);
        if (octop != null && qwenpaw != null && (octop.issuer.equals(qwenpaw.issuer)
                || octop.credential.equalsIgnoreCase(qwenpaw.credential)
                || octop.instance.toLowerCase(Locale.ROOT).equals(qwenpaw.instance.toLowerCase(Locale.ROOT))
                || octop.key.equals(qwenpaw.key))) {
            throw new IllegalStateException("Employee identity issuers require separate credentials, instances and keys");
        }
    }

    private static Trust loadQwenpaw(String file, ObjectMapper mapper) {
        if (file.isEmpty()) {
            return null;
        }
        try {
            JsonNode trust = mapper.readTree(Paths.get(file).toFile());
            if (trust == null || !trust.isObject() || trust.size() != 6
                    || !trust.path("issuer").asText().matches("https://[^/?#@]+(?:/[^?#]*)?")) {
                throw new IllegalArgumentException("Invalid QwenPaw employee identity configuration");
            }
            return new Trust(trust.path("issuer").asText(), trust.path("audience").asText(),
                    trust.path("instance").asText(), trust.path("keyCode").asText(),
                    trust.path("publicKeyFile").asText(), trust.path("linksFile").asText(),
                    "qwenpaw_instance_id", "[0-9a-f]{32}", mapper);
        } catch (Exception error) {
            throw new IllegalStateException("Could not load QwenPaw employee trust", error);
        }
    }

    private static RSAPublicKey loadKey(String file) {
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
            throw new IllegalStateException("Invalid employee public key", error);
        }
    }

    public Context authenticate(String secret, String octopAssertion, String qwenpawAssertion) {
        if ((octopAssertion == null) == (qwenpawAssertion == null)) {
            throw unauthorized();
        }
        Trust trust = octopAssertion != null ? octop : qwenpaw;
        String assertion = octopAssertion != null ? octopAssertion : qwenpawAssertion;
        if (trust == null || secret == null || secret.length() > 256 || assertion.length() > 8192) {
            throw unauthorized();
        }
        ApiKey caller = keys.authenticate(secret);
        if (caller == null || !trust.credential.equals(caller.getKeyCode())
                || !caller.scopeList().equals(Collections.singletonList(ApiKey.SCOPE_EMPLOYEE_READ))) {
            throw unauthorized();
        }
        limiter.check(caller);
        JWTClaimsSet claims = verify(assertion, trust);
        Long userId = trust.links.get(claims.getSubject());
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
                    trust.instance, claims.getJWTID(), claims.getExpirationTime().toInstant().getEpochSecond());
        } catch (DuplicateKeyException duplicate) {
            throw unauthorized();
        }
        return new Context(caller, user);
    }

    private JWTClaimsSet verify(String assertion, Trust trust) {
        try {
            SignedJWT jwt = SignedJWT.parse(assertion);
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
                    || !jwt.verify(new RSASSAVerifier(trust.key))) {
                throw unauthorized();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date now = new Date(), expiry = claims.getExpirationTime(), issued = claims.getIssueTime();
            if (!trust.issuer.equals(claims.getIssuer())
                    || !Collections.singletonList(trust.audience).equals(claims.getAudience())
                    || !trust.instance.equals(claims.getStringClaim(trust.instanceClaim))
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
        return new UnauthorizedException("员工身份无法验证");
    }

    private static final class Trust {
        private final String issuer;
        private final String audience;
        private final String instance;
        private final String credential;
        private final String instanceClaim;
        private final RSAPublicKey key;
        private final Map<String, Long> links;

        private Trust(String issuer, String audience, String instance, String credential, String pemFile,
                String linksFile, String instanceClaim, String subjectPattern, ObjectMapper mapper) {
            if (issuer.isEmpty() || audience.isEmpty() || instance.isEmpty() || instance.length() > 128
                    || credential.isEmpty() || pemFile.isEmpty() || linksFile.isEmpty()) {
                throw new IllegalStateException("Incomplete employee identity configuration");
            }
            this.issuer = issuer;
            this.audience = audience;
            this.instance = instance;
            this.credential = credential;
            this.instanceClaim = instanceClaim;
            key = loadKey(pemFile);
            try {
                links = Collections.unmodifiableMap(mapper.readValue(
                        Paths.get(linksFile).toFile(), new TypeReference<Map<String, Long>>() {}));
                if (links.entrySet().stream().anyMatch(entry -> !entry.getKey().matches(subjectPattern)
                        || entry.getValue() == null || entry.getValue() <= 0)
                        || new HashSet<Long>(links.values()).size() != links.size()) {
                    throw new IllegalArgumentException("Invalid employee identity bindings");
                }
            } catch (Exception error) {
                throw new IllegalStateException("Could not load employee identity bindings", error);
            }
        }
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

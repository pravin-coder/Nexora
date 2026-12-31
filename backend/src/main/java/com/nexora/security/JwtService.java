package com.nexora.security;

import com.nexora.config.NexoraProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;

@Service
public class JwtService {
    private final NexoraProperties properties;
    private final SecretKey signingKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public JwtService(NexoraProperties properties) {
        this.properties = properties;
        byte[] keyBytes = deriveKeyBytes(properties.getJwt().getSecret());
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
    }

    private byte[] deriveKeyBytes(String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static final String TOKEN_TYPE_MEDIA = "media";
    public static final String CLAIM_TOKEN_VERSION = "tv";
    public static final long MEDIA_TOKEN_TTL_SECONDS = 120L;

    public String generateAccessToken(String userId, String email, String role, String storageUuid, int tokenVersion) {
        Instant now = Instant.now();
        Instant exp = now.plus(properties.getJwt().getAccessTtlMinutes(), ChronoUnit.MINUTES);
        return Jwts.builder()
                .subject(userId)
                .claim("email", email)
                .claim("role", role)
                .claim("suuid", storageUuid)
                .claim(CLAIM_TOKEN_VERSION, tokenVersion)
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    public String generateMediaToken(String userId, String fileId, String purpose, int tokenVersion) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(MEDIA_TOKEN_TTL_SECONDS);
        return Jwts.builder()
                .subject(userId)
                .claim("typ", TOKEN_TYPE_MEDIA)
                .claim("fid", fileId)
                .claim("pur", purpose)
                .claim(CLAIM_TOKEN_VERSION, tokenVersion)
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    public Claims parseAccessToken(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public String generateOpaqueRefreshToken() {
        byte[] bytes = new byte[48];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String hashToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public long accessTtlSeconds() {
        return properties.getJwt().getAccessTtlMinutes() * 60L;
    }

    public Instant refreshExpiresAt() {
        return Instant.now().plus(properties.getJwt().getRefreshTtlDays(), ChronoUnit.DAYS);
    }
}

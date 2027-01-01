package com.nexora.service;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import com.nexora.model.UserRecord;
import com.nexora.repository.AuditLogRepository;
import com.nexora.repository.RefreshTokenRepository;
import com.nexora.repository.UserRepository;
import com.nexora.security.JwtAuthenticationFilter;
import com.nexora.security.JwtService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class AuthService {
    private final NexoraProperties properties;
    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuditLogRepository auditLogRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final StoragePathService storagePathService;

    public record UserProfileDto(
            String id,
            String email,
            String displayName,
            String role,
            long quotaBytes,
            long usedBytes,
            boolean enabled,
            Instant createdAt
    ) {}

    public record AuthResult(
            String accessToken,
            String refreshToken,
            long expiresIn,
            UserProfileDto user
    ) {}

    public AuthService(
            NexoraProperties properties,
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            AuditLogRepository auditLogRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            StoragePathService storagePathService
    ) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.auditLogRepository = auditLogRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.storagePathService = storagePathService;
    }

    public AuthResult register(String email, String password, String displayName, String ip, HttpServletResponse response) {
        String normalizedEmail = email.trim().toLowerCase();
        if (userRepository.findByEmail(normalizedEmail).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "An account with this email already exists");
        }

        String userId = UUID.randomUUID().toString();
        String storageUuid = UUID.randomUUID().toString();
        Instant now = Instant.now();

        UserRecord user = new UserRecord(
                userId,
                normalizedEmail,
                passwordEncoder.encode(password),
                displayName.trim(),
                "ROLE_USER",
                storageUuid,
                properties.getDefaultUserQuotaBytes(),
                0L,
                true,
                0,
                now,
                now
        );

        storagePathService.provisionUserRoot(storageUuid);
        userRepository.insert(user);
        auditLogRepository.log(userId, normalizedEmail, "USER_REGISTER", "USER", userId,
                "Provisioned isolated storage u_" + storageUuid, ip);

        return issueTokensAndCookies(user, response);
    }

    public AuthResult login(String email, String password, String ip, HttpServletResponse response) {
        String normalizedEmail = email.trim().toLowerCase();
        UserRecord user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password"));

        if (!passwordEncoder.matches(password, user.passwordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        if (!user.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "This account has been disabled by an administrator");
        }

        // Persist refresh token conditionally on enabled=1 and matching token_version
        // so a concurrent admin disable/reset cannot be bypassed during password verification.
        AuthResult result = issueTokensAndCookies(user, response, true);
        auditLogRepository.log(user.id(), user.email(), "USER_LOGIN", "USER", user.id(), "Signed in", ip);
        return result;
    }

    @Transactional
    public AuthResult refresh(String bodyRefreshToken, HttpServletRequest request, HttpServletResponse response) {
        String rawRefresh = (bodyRefreshToken != null && !bodyRefreshToken.isBlank())
                ? bodyRefreshToken.trim()
                : extractCookie(request, JwtAuthenticationFilter.REFRESH_COOKIE_NAME);

        if (rawRefresh == null || rawRefresh.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Missing refresh token");
        }

        String tokenHash = jwtService.hashToken(rawRefresh);
        RefreshTokenRepository.RefreshTokenRow row = refreshTokenRepository.findByHash(tokenHash)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Invalid refresh token"));

        if (row.revoked() || row.expiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Refresh token expired or revoked");
        }

        UserRecord user = userRepository.findById(row.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));

        if (!user.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Account disabled");
        }

        // Atomically consume the refresh token so concurrent replays or admin revocations cannot both succeed.
        if (refreshTokenRepository.revokeIfActive(row.id()) != 1) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Refresh token expired or revoked");
        }

        // Re-verify account status and token_version right before issuing a rotated token.
        UserRecord freshUser = userRepository.findById(row.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        if (!freshUser.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Account disabled");
        }
        if (freshUser.tokenVersion() != user.tokenVersion()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Session revoked");
        }

        return issueTokensAndCookies(freshUser, response, true);
    }

    @Transactional
    public void logout(String bodyRefreshToken, HttpServletRequest request, HttpServletResponse response) {
        String rawRefresh = (bodyRefreshToken != null && !bodyRefreshToken.isBlank())
                ? bodyRefreshToken.trim()
                : extractCookie(request, JwtAuthenticationFilter.REFRESH_COOKIE_NAME);

        if (rawRefresh != null && !rawRefresh.isBlank()) {
            String tokenHash = jwtService.hashToken(rawRefresh);
            // Revoke the user's refresh-token family and bump token_version so a racing
            // refresh cannot leave a valid rotated session active after logout.
            refreshTokenRepository.findByHash(tokenHash).ifPresentOrElse(
                    row -> {
                        userRepository.incrementTokenVersion(row.userId());
                        refreshTokenRepository.revokeAllForUser(row.userId());
                    },
                    () -> refreshTokenRepository.revokeByHash(tokenHash)
            );
        }

        clearCookie(response, JwtAuthenticationFilter.ACCESS_COOKIE_NAME);
        clearCookie(response, JwtAuthenticationFilter.REFRESH_COOKIE_NAME);
    }

    public void logoutAll(String userId, String email, String ip, HttpServletResponse response) {
        userRepository.incrementTokenVersion(userId);
        refreshTokenRepository.revokeAllForUser(userId);
        clearCookie(response, JwtAuthenticationFilter.ACCESS_COOKIE_NAME);
        clearCookie(response, JwtAuthenticationFilter.REFRESH_COOKIE_NAME);
        auditLogRepository.log(userId, email, "USER_LOGOUT_ALL", "USER", userId,
                "Revoked all refresh tokens and incremented token_version", ip);
    }

    @Transactional
    public AuthResult changePassword(
            String userId,
            String currentPassword,
            String newPassword,
            String ip,
            HttpServletResponse response
    ) {
        UserRecord user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        if (!user.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Account disabled");
        }
        if (!passwordEncoder.matches(currentPassword, user.passwordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Current password is incorrect");
        }
        if (currentPassword.equals(newPassword)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "New password must differ from current password");
        }

        String encodedNewPassword = passwordEncoder.encode(newPassword);
        int updatedRows = userRepository.updatePasswordIfEnabledAndMatches(
                userId,
                user.passwordHash(),
                user.tokenVersion(),
                encodedNewPassword
        );
        if (updatedRows != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Account status or password changed concurrently; please sign in again"
            );
        }

        refreshTokenRepository.revokeAllForUser(userId);
        UserRecord updated = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        if (!updated.enabled() || updated.tokenVersion() != user.tokenVersion() + 1) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Session revoked or account disabled");
        }
        auditLogRepository.log(userId, user.email(), "USER_PASSWORD_CHANGE", "USER", userId,
                "Password changed, token_version incremented, and prior sessions revoked", ip);
        return issueTokensAndCookies(updated, response, true);
    }

    public AuthResult issueSessionForUser(UserRecord user, HttpServletResponse response) {
        return issueTokensAndCookies(user, response, true);
    }

    public UserProfileDto toProfile(UserRecord user) {
        return new UserProfileDto(
                user.id(),
                user.email(),
                user.displayName(),
                user.role(),
                user.quotaBytes(),
                user.usedBytes(),
                user.enabled(),
                user.createdAt()
        );
    }

    private AuthResult issueTokensAndCookies(UserRecord user, HttpServletResponse response) {
        return issueTokensAndCookies(user, response, false);
    }

    private AuthResult issueTokensAndCookies(UserRecord user, HttpServletResponse response, boolean requireEnabledAndVersion) {
        String accessToken = jwtService.generateAccessToken(
                user.id(), user.email(), user.role(), user.storageUuid(), user.tokenVersion()
        );
        String refreshToken = jwtService.generateOpaqueRefreshToken();
        String refreshHash = jwtService.hashToken(refreshToken);

        if (requireEnabledAndVersion) {
            int inserted = refreshTokenRepository.insertIfEnabledAndTokenVersion(
                    UUID.randomUUID().toString(),
                    user.id(),
                    refreshHash,
                    jwtService.refreshExpiresAt(),
                    user.tokenVersion()
            );
            if (inserted != 1) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "Session revoked or account disabled");
            }
        } else {
            refreshTokenRepository.insert(
                    UUID.randomUUID().toString(),
                    user.id(),
                    refreshHash,
                    jwtService.refreshExpiresAt()
            );
        }

        setCookie(response, JwtAuthenticationFilter.ACCESS_COOKIE_NAME, accessToken,
                Duration.ofSeconds(jwtService.accessTtlSeconds()));
        setCookie(response, JwtAuthenticationFilter.REFRESH_COOKIE_NAME, refreshToken,
                Duration.ofDays(properties.getJwt().getRefreshTtlDays()));

        return new AuthResult(accessToken, refreshToken, jwtService.accessTtlSeconds(), toProfile(user));
    }

    private void setCookie(HttpServletResponse response, String name, String value, Duration maxAge) {
        ResponseCookie cookie = ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(properties.getJwt().isCookieSecure())
                .sameSite(properties.getJwt().getCookieSameSite())
                .path("/")
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void clearCookie(HttpServletResponse response, String name) {
        ResponseCookie cookie = ResponseCookie.from(name, "")
                .httpOnly(true)
                .secure(properties.getJwt().isCookieSecure())
                .sameSite(properties.getJwt().getCookieSameSite())
                .path("/")
                .maxAge(Duration.ZERO)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private String extractCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}

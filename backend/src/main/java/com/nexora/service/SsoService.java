package com.nexora.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import com.nexora.model.UserRecord;
import com.nexora.repository.AuditLogRepository;
import com.nexora.repository.SsoIdentityRepository;
import com.nexora.repository.UserRepository;
import com.nexora.security.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class SsoService {
    private static final Logger log = LoggerFactory.getLogger(SsoService.class);
    private static final String STATE_COOKIE_NAME = "nexora_sso_state";
    private static final String PROVIDER_KEY = "oidc";
    private static final String GOOGLE_ISSUER_URI = "https://accounts.google.com";
    private static final String GOOGLE_AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";
    private static final String GOOGLE_USERINFO_ENDPOINT = "https://openidconnect.googleapis.com/v1/userinfo";

    public record SsoStatusDto(
            boolean enabled,
            boolean configured,
            String providerName,
            boolean allowAutoProvision,
            boolean allowAccountLinkingByEmail
    ) {}

    private final NexoraProperties properties;
    private final UserRepository userRepository;
    private final SsoIdentityRepository ssoIdentityRepository;
    private final AuditLogRepository auditLogRepository;
    private final StoragePathService storagePathService;
    private final PasswordEncoder passwordEncoder;
    private final AuthService authService;
    private final ObjectMapper objectMapper;
    private final SecretKey stateKey;
    private final SecureRandom secureRandom = new SecureRandom();
    private final HttpClient httpClient;

    private final AtomicBoolean enabledOverride;
    private final AtomicBoolean autoProvisionOverride;
    private final AtomicBoolean emailLinkingOverride;

    public SsoService(
            NexoraProperties properties,
            UserRepository userRepository,
            SsoIdentityRepository ssoIdentityRepository,
            AuditLogRepository auditLogRepository,
            StoragePathService storagePathService,
            PasswordEncoder passwordEncoder,
            AuthService authService,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.ssoIdentityRepository = ssoIdentityRepository;
        this.auditLogRepository = auditLogRepository;
        this.storagePathService = storagePathService;
        this.passwordEncoder = passwordEncoder;
        this.authService = authService;
        this.objectMapper = objectMapper;
        this.enabledOverride = new AtomicBoolean(properties.getSso().isEnabled());
        this.autoProvisionOverride = new AtomicBoolean(properties.getSso().isAllowAutoProvision());
        this.emailLinkingOverride = new AtomicBoolean(properties.getSso().isAllowAccountLinkingByEmail());
        this.stateKey = deriveKey(properties.getJwt().getSecret());
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public SsoStatusDto getStatus() {
        boolean configured = isConfigured();
        return new SsoStatusDto(
                enabledOverride.get() && configured,
                configured,
                providerName(),
                autoProvisionOverride.get(),
                emailLinkingOverride.get()
        );
    }

    public SsoStatusDto updatePolicy(Boolean enabled, Boolean allowAutoProvision, Boolean allowAccountLinkingByEmail) {
        if (enabled != null) enabledOverride.set(enabled);
        if (allowAutoProvision != null) autoProvisionOverride.set(allowAutoProvision);
        if (allowAccountLinkingByEmail != null) emailLinkingOverride.set(allowAccountLinkingByEmail);
        return getStatus();
    }

    public boolean isConfigured() {
        NexoraProperties.Sso sso = properties.getSso();
        return (!isGoogleProvider(sso) || hasGoogleIssuer(sso))
                && notBlank(authorizationEndpoint())
                && notBlank(tokenEndpoint())
                && notBlank(userinfoEndpoint())
                && notBlank(sso.getClientId())
                && (!isGoogleProvider(sso) || notBlank(sso.getClientSecret()))
                && notBlank(sso.getRedirectUri())
                && isValidRedirectUri(sso.getRedirectUri());
    }

    public String buildAuthorizationRedirect(HttpServletResponse response) {
        if (!enabledOverride.get() || !isConfigured()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SSO is not enabled or configured on this server");
        }
        NexoraProperties.Sso sso = properties.getSso();
        String state = randomUrlSafe(24);
        String codeVerifier = randomUrlSafe(48);
        String codeChallenge = sha256Base64Url(codeVerifier);

        Instant now = Instant.now();
        String stateJwt = Jwts.builder()
                .claim("state", state)
                .claim("verifier", codeVerifier)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(300)))
                .signWith(stateKey, Jwts.SIG.HS256)
                .compact();

        ResponseCookie stateCookie = ResponseCookie.from(STATE_COOKIE_NAME, stateJwt)
                .httpOnly(true)
                .secure(properties.getJwt().isCookieSecure())
                .sameSite("Lax")
                .path(stateCookiePath())
                .maxAge(Duration.ofSeconds(300))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, stateCookie.toString());

        String endpoint = authorizationEndpoint();
        String sep = endpoint.contains("?") ? "&" : "?";
        return endpoint + sep
                + "response_type=code"
                + "&client_id=" + encode(sso.getClientId())
                + "&redirect_uri=" + encode(sso.getRedirectUri())
                + "&scope=" + encode(sso.getScopes())
                + "&state=" + encode(state)
                + "&code_challenge=" + encode(codeChallenge)
                + "&code_challenge_method=S256";
    }

    public void handleCallback(
            String code,
            String state,
            String error,
            String errorDescription,
            HttpServletRequest request,
            HttpServletResponse response,
            String ip
    ) {
        clearStateCookie(response);

        if (notBlank(error)) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    notBlank(errorDescription) ? errorDescription : "Identity provider rejected sign-in (" + error + ")"
            );
        }
        if (!enabledOverride.get() || !isConfigured()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SSO is not enabled or configured");
        }
        if (!notBlank(code) || !notBlank(state)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Missing authorization code or state parameter");
        }

        String stateCookie = extractCookie(request, STATE_COOKIE_NAME);
        if (!notBlank(stateCookie)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Missing or expired SSO state cookie");
        }

        Claims claims;
        try {
            claims = Jwts.parser().verifyWith(stateKey).build().parseSignedClaims(stateCookie).getPayload();
        } catch (JwtException | IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid or expired SSO state token");
        }

        String expectedState = claims.get("state", String.class);
        String codeVerifier = claims.get("verifier", String.class);
        if (expectedState == null || !expectedState.equals(state)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SSO state mismatch");
        }

        JsonNode tokenJson = exchangeCodeForToken(code, codeVerifier);
        String accessToken = tokenJson.path("access_token").asText("");
        if (!notBlank(accessToken)) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Identity provider did not return an access token");
        }

        JsonNode userInfo = fetchUserInfo(accessToken);
        String subject = userInfo.path("sub").asText("");
        String email = userInfo.path("email").asText("").trim().toLowerCase();
        boolean emailVerified = isEmailVerified(userInfo);
        String displayName = userInfo.path("name").asText("");
        if (!notBlank(subject)) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Identity provider response missing subject (sub)");
        }
        if (!notBlank(displayName)) {
            displayName = notBlank(email) ? email.substring(0, email.indexOf('@') > 0 ? email.indexOf('@') : email.length()) : "SSO User";
        }

        UserRecord user = resolveOrProvisionUser(subject, email, emailVerified, displayName, ip);
        if (!user.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "This account has been disabled by an administrator");
        }

        authService.issueSessionForUser(user, response);
        auditLogRepository.log(user.id(), user.email(), "USER_LOGIN_SSO", "USER", user.id(),
                "Signed in via " + providerName(), ip);
    }

    public UserRecord resolveOrProvisionUser(String subject, String email, boolean emailVerified, String displayName, String ip) {
        // 1. Existing linked SSO identity
        Optional<SsoIdentityRepository.SsoIdentityRow> linked =
                ssoIdentityRepository.findByProviderAndSubject(PROVIDER_KEY, subject);
        if (linked.isPresent()) {
            return userRepository.findById(linked.get().userId())
                    .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Linked account not found"));
        }

        // 2. Link by matching email only if policy is explicitly enabled AND IdP verified the email
        if (notBlank(email) && emailLinkingOverride.get()) {
            Optional<UserRecord> byEmail = userRepository.findByEmail(email);
            if (byEmail.isPresent()) {
                UserRecord existing = byEmail.get();
                if (!emailVerified) {
                    auditLogRepository.log(
                            existing.id(),
                            existing.email(),
                            "SSO_IDENTITY_LINK_REJECTED",
                            "USER",
                            existing.id(),
                            "Rejected OIDC linking because email_verified claim was not true",
                            ip
                    );
                    throw new ApiException(
                            HttpStatus.FORBIDDEN,
                            "Cannot link SSO identity: email address is not verified by the identity provider"
                    );
                }
                ssoIdentityRepository.link(existing.id(), PROVIDER_KEY, subject, email);
                auditLogRepository.log(existing.id(), existing.email(), "SSO_IDENTITY_LINKED", "USER", existing.id(),
                        "Linked OIDC identity by verified matching email", ip);
                return existing;
            }
        } else if (notBlank(email) && userRepository.findByEmail(email).isPresent()) {
            // Email belongs to an existing local account and email linking is disabled
            auditLogRepository.log(
                    null,
                    email,
                    "SSO_IDENTITY_LINK_REJECTED",
                    "USER",
                    null,
                    "Rejected OIDC login because email account linking is disabled",
                    ip
            );
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "An account with this email already exists. Automatic SSO email linking is disabled."
            );
        }

        // 3. Auto-provision new isolated user if enabled
        if (!autoProvisionOverride.get()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "No Nexora account is linked to this SSO identity");
        }
        if (!notBlank(email)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Email claim is required to provision a new account");
        }
        if (!emailVerified) {
            auditLogRepository.log(
                    null,
                    email,
                    "SSO_USER_PROVISION_REJECTED",
                    "USER",
                    null,
                    "Rejected OIDC provisioning because email_verified claim was not true",
                    ip
            );
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "Cannot provision an account: email address is not verified by the identity provider"
            );
        }

        String userId = UUID.randomUUID().toString();
        String storageUuid = UUID.randomUUID().toString();
        Instant now = Instant.now();
        String randomPassword = randomUrlSafe(36);

        UserRecord newUser = new UserRecord(
                userId,
                email,
                passwordEncoder.encode(randomPassword),
                displayName.length() > 80 ? displayName.substring(0, 80) : displayName,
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
        userRepository.insert(newUser);
        ssoIdentityRepository.link(userId, PROVIDER_KEY, subject, email);
        auditLogRepository.log(userId, email, "USER_PROVISIONED_SSO", "USER", userId,
                "Provisioned isolated storage u_" + storageUuid + " via SSO", ip);
        return newUser;
    }

    private JsonNode exchangeCodeForToken(String code, String codeVerifier) {
        NexoraProperties.Sso sso = properties.getSso();
        StringBuilder form = new StringBuilder();
        form.append("grant_type=authorization_code")
                .append("&code=").append(encode(code))
                .append("&redirect_uri=").append(encode(sso.getRedirectUri()))
                .append("&client_id=").append(encode(sso.getClientId()));
        if (notBlank(sso.getClientSecret())) {
            form.append("&client_secret=").append(encode(sso.getClientSecret()));
        }
        if (notBlank(codeVerifier)) {
            form.append("&code_verifier=").append(encode(codeVerifier));
        }

        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(tokenEndpoint()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("OIDC token exchange failed with HTTP {}", resp.statusCode());
                throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to exchange SSO authorization code");
            }
            return objectMapper.readTree(resp.body());
        } catch (ApiException ex) {
            throw ex;
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("OIDC token request failed: {}", ex.getMessage());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Could not reach SSO token endpoint");
        }
    }

    private JsonNode fetchUserInfo(String accessToken) {
        NexoraProperties.Sso sso = properties.getSso();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(userinfoEndpoint()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("OIDC userinfo failed with HTTP {}", resp.statusCode());
                throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch SSO user profile");
            }
            return objectMapper.readTree(resp.body());
        } catch (ApiException ex) {
            throw ex;
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("OIDC userinfo request failed: {}", ex.getMessage());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Could not reach SSO userinfo endpoint");
        }
    }

    private void clearStateCookie(HttpServletResponse response) {
        ResponseCookie cleared = ResponseCookie.from(STATE_COOKIE_NAME, "")
                .httpOnly(true)
                .secure(properties.getJwt().isCookieSecure())
                .sameSite("Lax")
                .path(stateCookiePath())
                .maxAge(Duration.ZERO)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cleared.toString());
    }

    private String authorizationEndpoint() {
        NexoraProperties.Sso sso = properties.getSso();
        if (notBlank(sso.getAuthorizationEndpoint())) return sso.getAuthorizationEndpoint();
        return isGoogleProvider(sso) && hasGoogleIssuer(sso) ? GOOGLE_AUTHORIZATION_ENDPOINT : "";
    }

    private String tokenEndpoint() {
        NexoraProperties.Sso sso = properties.getSso();
        if (notBlank(sso.getTokenEndpoint())) return sso.getTokenEndpoint();
        return isGoogleProvider(sso) && hasGoogleIssuer(sso) ? GOOGLE_TOKEN_ENDPOINT : "";
    }

    private String userinfoEndpoint() {
        NexoraProperties.Sso sso = properties.getSso();
        if (notBlank(sso.getUserinfoEndpoint())) return sso.getUserinfoEndpoint();
        return isGoogleProvider(sso) && hasGoogleIssuer(sso) ? GOOGLE_USERINFO_ENDPOINT : "";
    }

    private String providerName() {
        NexoraProperties.Sso sso = properties.getSso();
        if (isGoogleProvider(sso)) return "Google";
        return notBlank(sso.getProviderName()) ? sso.getProviderName() : "Single Sign-On";
    }

    private static boolean isGoogleProvider(NexoraProperties.Sso sso) {
        return "google".equalsIgnoreCase(sso.getProvider() == null ? "" : sso.getProvider().trim());
    }

    private static boolean hasGoogleIssuer(NexoraProperties.Sso sso) {
        String issuer = sso.getIssuerUri() == null ? "" : sso.getIssuerUri().trim();
        while (issuer.endsWith("/")) {
            issuer = issuer.substring(0, issuer.length() - 1);
        }
        return GOOGLE_ISSUER_URI.equalsIgnoreCase(issuer);
    }

    private static boolean isValidRedirectUri(String redirectUri) {
        try {
            URI uri = URI.create(redirectUri);
            return uri.isAbsolute() && notBlank(uri.getHost());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String stateCookiePath() {
        String redirectUri = properties.getSso().getRedirectUri();
        if (!notBlank(redirectUri)) {
            return "/api/v1/auth/sso";
        }
        try {
            String path = URI.create(redirectUri).getPath();
            return notBlank(path) ? path : "/";
        } catch (IllegalArgumentException ex) {
            return "/api/v1/auth/sso";
        }
    }

    private String extractCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }

    private String randomUrlSafe(int numBytes) {
        byte[] bytes = new byte[numBytes];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha256Base64Url(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private SecretKey deriveKey(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(("sso:" + secret).getBytes(StandardCharsets.UTF_8));
            return Keys.hmacShaKeyFor(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static boolean isEmailVerified(JsonNode userInfo) {
        if (userInfo == null) {
            return false;
        }
        JsonNode claim = userInfo.path("email_verified");
        if (claim.isBoolean()) {
            return claim.asBoolean(false);
        }
        if (claim.isTextual()) {
            return "true".equalsIgnoreCase(claim.asText("").trim());
        }
        return false;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}

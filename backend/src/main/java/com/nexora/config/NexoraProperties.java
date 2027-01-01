package com.nexora.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.List;

@ConfigurationProperties(prefix = "nexora")
public class NexoraProperties {
    private String storageRoot = "./data/storage";
    private String tempDir = "./data/tmp";
    private String backupSyncDir = "./data/backup-sync";
    private String publicBaseUrl = "https://homeserver.tail9f57bb.ts.net";
    private String corsAllowedOrigins = "https://homeserver.tail9f57bb.ts.net,http://localhost:5173";
    private long defaultUserQuotaBytes = 21474836480L;
    private long maxFileSizeBytes = 524288000L;
    private long uploadChunkSizeBytes = 5242880L;
    private long diskReserveBytes = 5368709120L; // 5 GiB default headroom reserve
    private boolean hardDiskReserve = true;
    private int maxConcurrentUploads = 2;
    private int uploadQueueCapacity = 16;
    private long uploadAcquireTimeoutMs = 3000L;
    private int maxThumbnailWorkers = 2;
    private int thumbnailQueueCapacity = 128;
    private int thumbnailMaxDimension = 480;
    private int rateLimitRpm = 120;
    private int rateLimitAuthRpm = 20;
    private int rateLimitUploadRpm = 30;
    private String trustedProxies = "127.0.0.1,::1,0:0:0:0:0:0:0:1,172.16.0.0/12";
    private Jwt jwt = new Jwt();
    private BootstrapAdmin bootstrapAdmin = new BootstrapAdmin();
    private Sso sso = new Sso();

    public static class Jwt {
        private String secret = "dev-only-insecure-secret-change-me-at-least-64-bytes-long-for-hs256-signing!!";
        private long accessTtlMinutes = 15;
        private long refreshTtlDays = 30;
        private boolean cookieSecure = false;
        private String cookieSameSite = "Lax";

        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
        public long getAccessTtlMinutes() { return accessTtlMinutes; }
        public void setAccessTtlMinutes(long accessTtlMinutes) { this.accessTtlMinutes = accessTtlMinutes; }
        public long getRefreshTtlDays() { return refreshTtlDays; }
        public void setRefreshTtlDays(long refreshTtlDays) { this.refreshTtlDays = refreshTtlDays; }
        public boolean isCookieSecure() { return cookieSecure; }
        public void setCookieSecure(boolean cookieSecure) { this.cookieSecure = cookieSecure; }
        public String getCookieSameSite() { return cookieSameSite; }
        public void setCookieSameSite(String cookieSameSite) { this.cookieSameSite = cookieSameSite; }
    }

    public static class BootstrapAdmin {
        private String email = "";
        private String password = "";

        public String getEmail() { return email; }
        public void setEmail(String email) { this.email = email; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public static class Sso {
        private boolean enabled = false;
        private String provider = "oidc";
        private String providerName = "Single Sign-On";
        private String issuerUri = "";
        private String authorizationEndpoint = "";
        private String tokenEndpoint = "";
        private String userinfoEndpoint = "";
        private String clientId = "";
        private String clientSecret = "";
        private String redirectUri = "";
        private String scopes = "openid profile email";
        private boolean allowAutoProvision = true;
        private boolean allowAccountLinkingByEmail = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getProviderName() { return providerName; }
        public void setProviderName(String providerName) { this.providerName = providerName; }
        public String getIssuerUri() { return issuerUri; }
        public void setIssuerUri(String issuerUri) { this.issuerUri = issuerUri; }
        public String getAuthorizationEndpoint() { return authorizationEndpoint; }
        public void setAuthorizationEndpoint(String authorizationEndpoint) { this.authorizationEndpoint = authorizationEndpoint; }
        public String getTokenEndpoint() { return tokenEndpoint; }
        public void setTokenEndpoint(String tokenEndpoint) { this.tokenEndpoint = tokenEndpoint; }
        public String getUserinfoEndpoint() { return userinfoEndpoint; }
        public void setUserinfoEndpoint(String userinfoEndpoint) { this.userinfoEndpoint = userinfoEndpoint; }
        public String getClientId() { return clientId; }
        public void setClientId(String clientId) { this.clientId = clientId; }
        public String getClientSecret() { return clientSecret; }
        public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }
        public String getRedirectUri() { return redirectUri; }
        public void setRedirectUri(String redirectUri) { this.redirectUri = redirectUri; }
        public String getScopes() { return scopes; }
        public void setScopes(String scopes) { this.scopes = scopes; }
        public boolean isAllowAutoProvision() { return allowAutoProvision; }
        public void setAllowAutoProvision(boolean allowAutoProvision) { this.allowAutoProvision = allowAutoProvision; }
        public boolean isAllowAccountLinkingByEmail() { return allowAccountLinkingByEmail; }
        public void setAllowAccountLinkingByEmail(boolean allowAccountLinkingByEmail) { this.allowAccountLinkingByEmail = allowAccountLinkingByEmail; }
    }

    public List<String> getCorsAllowedOriginList() {
        return Arrays.stream(corsAllowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    public String getStorageRoot() { return storageRoot; }
    public void setStorageRoot(String storageRoot) { this.storageRoot = storageRoot; }
    public String getTempDir() { return tempDir; }
    public void setTempDir(String tempDir) { this.tempDir = tempDir; }
    public String getBackupSyncDir() { return backupSyncDir; }
    public void setBackupSyncDir(String backupSyncDir) { this.backupSyncDir = backupSyncDir; }
    public String getPublicBaseUrl() { return publicBaseUrl; }
    public void setPublicBaseUrl(String publicBaseUrl) { this.publicBaseUrl = publicBaseUrl; }
    public String getCorsAllowedOrigins() { return corsAllowedOrigins; }
    public void setCorsAllowedOrigins(String corsAllowedOrigins) { this.corsAllowedOrigins = corsAllowedOrigins; }
    public long getDefaultUserQuotaBytes() { return defaultUserQuotaBytes; }
    public void setDefaultUserQuotaBytes(long defaultUserQuotaBytes) { this.defaultUserQuotaBytes = defaultUserQuotaBytes; }
    public long getMaxFileSizeBytes() { return maxFileSizeBytes; }
    public void setMaxFileSizeBytes(long maxFileSizeBytes) { this.maxFileSizeBytes = maxFileSizeBytes; }
    public long getUploadChunkSizeBytes() { return uploadChunkSizeBytes; }
    public void setUploadChunkSizeBytes(long uploadChunkSizeBytes) { this.uploadChunkSizeBytes = uploadChunkSizeBytes; }
    public long getDiskReserveBytes() { return diskReserveBytes; }
    public void setDiskReserveBytes(long diskReserveBytes) { this.diskReserveBytes = diskReserveBytes; }
    public boolean isHardDiskReserve() { return hardDiskReserve; }
    public void setHardDiskReserve(boolean hardDiskReserve) { this.hardDiskReserve = hardDiskReserve; }
    public int getMaxConcurrentUploads() { return maxConcurrentUploads; }
    public void setMaxConcurrentUploads(int maxConcurrentUploads) { this.maxConcurrentUploads = maxConcurrentUploads; }
    public int getUploadQueueCapacity() { return uploadQueueCapacity; }
    public void setUploadQueueCapacity(int uploadQueueCapacity) { this.uploadQueueCapacity = uploadQueueCapacity; }
    public long getUploadAcquireTimeoutMs() { return uploadAcquireTimeoutMs; }
    public void setUploadAcquireTimeoutMs(long uploadAcquireTimeoutMs) { this.uploadAcquireTimeoutMs = uploadAcquireTimeoutMs; }
    public int getMaxThumbnailWorkers() { return maxThumbnailWorkers; }
    public void setMaxThumbnailWorkers(int maxThumbnailWorkers) { this.maxThumbnailWorkers = maxThumbnailWorkers; }
    public int getThumbnailQueueCapacity() { return thumbnailQueueCapacity; }
    public void setThumbnailQueueCapacity(int thumbnailQueueCapacity) { this.thumbnailQueueCapacity = thumbnailQueueCapacity; }
    public int getThumbnailMaxDimension() { return thumbnailMaxDimension; }
    public void setThumbnailMaxDimension(int thumbnailMaxDimension) { this.thumbnailMaxDimension = thumbnailMaxDimension; }
    public int getRateLimitRpm() { return rateLimitRpm; }
    public void setRateLimitRpm(int rateLimitRpm) { this.rateLimitRpm = rateLimitRpm; }
    public int getRateLimitAuthRpm() { return rateLimitAuthRpm; }
    public void setRateLimitAuthRpm(int rateLimitAuthRpm) { this.rateLimitAuthRpm = rateLimitAuthRpm; }
    public int getRateLimitUploadRpm() { return rateLimitUploadRpm; }
    public void setRateLimitUploadRpm(int rateLimitUploadRpm) { this.rateLimitUploadRpm = rateLimitUploadRpm; }
    public String getTrustedProxies() { return trustedProxies; }
    public void setTrustedProxies(String trustedProxies) { this.trustedProxies = trustedProxies; }
    public List<String> getTrustedProxyList() {
        return Arrays.stream(trustedProxies.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
    public Jwt getJwt() { return jwt; }
    public void setJwt(Jwt jwt) { this.jwt = jwt; }
    public BootstrapAdmin getBootstrapAdmin() { return bootstrapAdmin; }
    public void setBootstrapAdmin(BootstrapAdmin bootstrapAdmin) { this.bootstrapAdmin = bootstrapAdmin; }
    public Sso getSso() { return sso; }
    public void setSso(Sso sso) { this.sso = sso; }
}

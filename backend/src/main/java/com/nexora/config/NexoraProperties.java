package com.nexora.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.List;

@ConfigurationProperties(prefix = "nexora")
public class NexoraProperties {
    private String storageRoot = "./data/storage";
    private String tempDir = "./data/tmp";
    private String publicBaseUrl = "https://homeserver.tail9f57bb.ts.net";
    private String corsAllowedOrigins = "https://homeserver.tail9f57bb.ts.net,http://localhost:5173";
    private long defaultUserQuotaBytes = 21474836480L;
    private long maxFileSizeBytes = 524288000L;
    private long uploadChunkSizeBytes = 5242880L;
    private int maxConcurrentUploads = 4;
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
}

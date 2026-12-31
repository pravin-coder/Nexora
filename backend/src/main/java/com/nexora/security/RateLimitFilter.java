package com.nexora.security;

import com.nexora.config.NexoraProperties;
import com.nexora.controller.ClientIpResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class RateLimitFilter extends OncePerRequestFilter {
    private static final long WINDOW_MS = 60_000L;

    private final NexoraProperties properties;
    private final ConcurrentHashMap<String, WindowCounter> counters = new ConcurrentHashMap<>();

    private static class WindowCounter {
        volatile long windowStartMs;
        final AtomicInteger count = new AtomicInteger(0);

        WindowCounter(long now) {
            this.windowStartMs = now;
        }
    }

    public RateLimitFilter(NexoraProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.startsWith("/actuator/health") || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        int limit = resolveLimit(path);
        String bucket = resolveBucket(path);
        String identity = resolveClientKey(request);
        String key = bucket + ":" + identity;

        long now = System.currentTimeMillis();
        WindowCounter counter = counters.compute(key, (k, existing) -> {
            if (existing == null || now - existing.windowStartMs >= WINDOW_MS) {
                return new WindowCounter(now);
            }
            return existing;
        });

        int current = counter.count.incrementAndGet();
        if (current > limit) {
            long retryAfter = Math.max(1L, (WINDOW_MS - (now - counter.windowStartMs)) / 1000L);
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("""
                    {"error":"Too Many Requests","message":"Rate limit exceeded","status":429,"timestamp":"%s"}
                    """.formatted(Instant.now().toString()).trim());
            return;
        }

        // Light periodic cleanup to prevent unbounded growth
        if (counters.size() > 5000) {
            counters.entrySet().removeIf(e -> now - e.getValue().windowStartMs >= WINDOW_MS * 2);
        }

        filterChain.doFilter(request, response);
    }

    private int resolveLimit(String path) {
        if (path.startsWith("/api/v1/auth/login") || path.startsWith("/api/v1/auth/register")) {
            return properties.getRateLimitAuthRpm();
        }
        if (path.startsWith("/api/v1/files/upload") || path.startsWith("/api/v1/uploads")) {
            return properties.getRateLimitUploadRpm();
        }
        return properties.getRateLimitRpm();
    }

    private String resolveBucket(String path) {
        if (path.startsWith("/api/v1/auth/login") || path.startsWith("/api/v1/auth/register")) {
            return "auth";
        }
        if (path.startsWith("/api/v1/files/upload") || path.startsWith("/api/v1/uploads")) {
            return "upload";
        }
        return "api";
    }

    private String resolveClientKey(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof NexoraPrincipal principal) {
            return "u:" + principal.userId();
        }
        return "ip:" + ClientIpResolver.resolve(request, properties.getTrustedProxyList());
    }
}

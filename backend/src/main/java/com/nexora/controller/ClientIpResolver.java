package com.nexora.controller;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collection;

public final class ClientIpResolver {
    private ClientIpResolver() {}

    /**
     * Resolves the client IP using only verified proxy hops (exact IPs or CIDR subnets).
     * Unauthenticated or direct connections cannot spoof X-Forwarded-For / X-Real-IP.
     */
    public static String resolve(HttpServletRequest request, Collection<String> trustedProxies) {
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return "unknown";
        }
        if (isTrustedProxy(remoteAddr, trustedProxies)) {
            String realIp = request.getHeader("X-Real-IP");
            if (realIp != null && !realIp.isBlank()) {
                return realIp.trim();
            }
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                // Take the rightmost entry appended by our trusted reverse proxy.
                String[] parts = forwarded.split(",");
                String candidate = parts[parts.length - 1].trim();
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        return remoteAddr;
    }

    public static boolean isTrustedProxy(String remoteAddr, Collection<String> trustedProxies) {
        if (remoteAddr == null || remoteAddr.isBlank() || trustedProxies == null || trustedProxies.isEmpty()) {
            return false;
        }
        for (String entry : trustedProxies) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String trimmed = entry.trim();
            if (trimmed.equals(remoteAddr)) {
                return true;
            }
            if (trimmed.contains("/") && matchesCidr(remoteAddr, trimmed)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesCidr(String ip, String cidr) {
        try {
            String[] parts = cidr.split("/", 2);
            int prefixLength = Integer.parseInt(parts[1].trim());
            byte[] addrBytes = InetAddress.getByName(ip).getAddress();
            byte[] networkBytes = InetAddress.getByName(parts[0].trim()).getAddress();
            if (addrBytes.length != networkBytes.length) {
                return false;
            }
            int maxBits = addrBytes.length * 8;
            if (prefixLength < 0 || prefixLength > maxBits) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            int remainingBits = prefixLength % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (addrBytes[i] != networkBytes[i]) {
                    return false;
                }
            }
            if (remainingBits > 0) {
                int mask = (0xFF << (8 - remainingBits)) & 0xFF;
                if ((addrBytes[fullBytes] & mask) != (networkBytes[fullBytes] & mask)) {
                    return false;
                }
            }
            return true;
        } catch (UnknownHostException | NumberFormatException ex) {
            return false;
        }
    }
}

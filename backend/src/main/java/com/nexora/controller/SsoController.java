package com.nexora.controller;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import com.nexora.service.SsoService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@RestController
public class SsoController {
    private final SsoService ssoService;
    private final NexoraProperties properties;

    public SsoController(SsoService ssoService, NexoraProperties properties) {
        this.ssoService = ssoService;
        this.properties = properties;
    }

    @GetMapping("/api/v1/auth/sso/status")
    public SsoService.SsoStatusDto status() {
        return ssoService.getStatus();
    }

    @GetMapping("/api/v1/auth/sso/start")
    public ResponseEntity<Void> start(HttpServletResponse response) {
        String redirectUrl = ssoService.buildAuthorizationRedirect(response);
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, redirectUrl)
                .build();
    }

    @GetMapping({"/api/v1/auth/sso/callback", "/login/oauth2/code/google"})
    public ResponseEntity<Void> callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error,
            @RequestParam(name = "error_description", required = false) String errorDescription,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        try {
            ssoService.handleCallback(
                    code,
                    state,
                    error,
                    errorDescription,
                    request,
                    response,
                    ClientIpResolver.resolve(request, properties.getTrustedProxyList())
            );
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, "/")
                    .build();
        } catch (ApiException ex) {
            String encoded = URLEncoder.encode(ex.getMessage(), StandardCharsets.UTF_8);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, "/?sso_error=" + encoded)
                    .build();
        }
    }
}

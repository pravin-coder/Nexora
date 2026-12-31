package com.nexora.controller;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import com.nexora.model.UserRecord;
import com.nexora.repository.UserRepository;
import com.nexora.security.NexoraPrincipal;
import com.nexora.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final AuthService authService;
    private final UserRepository userRepository;
    private final NexoraProperties properties;

    public record RegisterRequest(
            @NotBlank @Email String email,
            @NotBlank @Size(min = 8, max = 128) String password,
            @NotBlank @Size(min = 1, max = 80) String displayName
    ) {}

    public record LoginRequest(
            @NotBlank @Email String email,
            @NotBlank String password
    ) {}

    public record RefreshRequest(String refreshToken) {}

    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 128) String newPassword
    ) {}

    public AuthController(AuthService authService, UserRepository userRepository, NexoraProperties properties) {
        this.authService = authService;
        this.userRepository = userRepository;
        this.properties = properties;
    }

    @PostMapping("/register")
    public ResponseEntity<AuthService.AuthResult> register(
            @Valid @RequestBody RegisterRequest req,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        AuthService.AuthResult result = authService.register(
                req.email(), req.password(), req.displayName(),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList()), response
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    @PostMapping("/login")
    public ResponseEntity<AuthService.AuthResult> login(
            @Valid @RequestBody LoginRequest req,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        return ResponseEntity.ok(authService.login(
                req.email(), req.password(),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList()), response
        ));
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthService.AuthResult> refresh(
            @RequestBody(required = false) RefreshRequest req,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String token = req == null ? null : req.refreshToken();
        return ResponseEntity.ok(authService.refresh(token, request, response));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @RequestBody(required = false) RefreshRequest req,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String token = req == null ? null : req.refreshToken();
        authService.logout(token, request, response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll(
            @AuthenticationPrincipal NexoraPrincipal principal,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Not authenticated");
        }
        authService.logoutAll(principal.userId(), principal.email(), ClientIpResolver.resolve(request, properties.getTrustedProxyList()), response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/change-password")
    public ResponseEntity<AuthService.AuthResult> changePassword(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @Valid @RequestBody ChangePasswordRequest req,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Not authenticated");
        }
        return ResponseEntity.ok(authService.changePassword(
                principal.userId(),
                req.currentPassword(),
                req.newPassword(),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList()),
                response
        ));
    }

    @GetMapping("/me")
    public ResponseEntity<AuthService.UserProfileDto> me(
            @AuthenticationPrincipal NexoraPrincipal principal
    ) {
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Not authenticated");
        }
        UserRecord user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        return ResponseEntity.ok(authService.toProfile(user));
    }
}

package com.nexora.security;

import java.security.Principal;

public record NexoraPrincipal(
        String userId,
        String email,
        String role,
        String storageUuid
) implements Principal {
    @Override
    public String getName() {
        return email;
    }
}

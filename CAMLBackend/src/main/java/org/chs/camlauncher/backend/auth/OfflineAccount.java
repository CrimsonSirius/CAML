package org.chs.camlauncher.backend.auth;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

public record OfflineAccount(String username) implements Account {
    public OfflineAccount {
        username = username == null ? null : username.trim();
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
    }

    public static UUID offlineUuid(String username) {
        String normalized = username == null ? "" : username.trim();
        return UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + normalized).getBytes(StandardCharsets.UTF_8)
        );
    }

    @Override
    public AuthSession login() {
        return new AuthSession(
                username,
                offlineUuid(username),
                UUID.randomUUID().toString().replace("-", ""),
                "legacy",
                "{}"
        );
    }
}

package org.chs.camlauncher.backend.settings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 默认账号、实例账号绑定、clientToken 与 authlib-injector 路径。
 */
final class AccountSettingsRepository {
    private final SettingsStore store;

    AccountSettingsRepository(SettingsStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    Optional<String> defaultAccountId() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.DEFAULT_ACCOUNT_KEY);
        return raw == null || raw.isBlank() ? Optional.empty() : Optional.of(raw.trim());
    }

    void setDefaultAccountId(String accountId) throws IOException {
        store.update(properties -> {
            if (accountId == null || accountId.isBlank()) {
                properties.remove(SettingsSchema.DEFAULT_ACCOUNT_KEY);
            } else {
                properties.setProperty(SettingsSchema.DEFAULT_ACCOUNT_KEY, accountId.trim());
            }
        });
    }

    Optional<String> instanceAccountId(Path gameDirectory, String instanceId)
            throws IOException {
        Map<String, String> states = SettingsCodec.parseInstanceAccounts(
                store.load().getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY));
        String value = states.get(SettingsCodec.instanceKey(gameDirectory, instanceId));
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
    }

    void setInstanceAccountId(Path gameDirectory, String instanceId, String accountId)
            throws IOException {
        store.update(properties -> {
            Map<String, String> states = SettingsCodec.parseInstanceAccounts(
                    properties.getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY));
            String key = SettingsCodec.instanceKey(gameDirectory, instanceId);
            if (accountId == null || accountId.isBlank()) {
                states.remove(key);
            } else {
                states.put(key, accountId.trim());
            }
            writeInstanceAccounts(properties, states);
        });
    }

    void clearInstanceAccount(String accountId) throws IOException {
        if (accountId == null || accountId.isBlank()) {
            return;
        }
        store.update(properties -> {
            Map<String, String> states = SettingsCodec.parseInstanceAccounts(
                    properties.getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY));
            if (states.values().removeIf(accountId::equals) && !states.isEmpty()) {
                properties.setProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY,
                        SettingsCodec.instanceAccountsJson(states));
            } else if (states.isEmpty()) {
                properties.remove(SettingsSchema.INSTANCE_ACCOUNTS_KEY);
            }
        });
    }

    List<SettingsService.InstanceAccountBinding> instanceAccountBindings() throws IOException {
        Map<String, String> states = SettingsCodec.parseInstanceAccounts(
                store.load().getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY));
        List<SettingsService.InstanceAccountBinding> bindings = new ArrayList<>(states.size());
        for (Map.Entry<String, String> entry : states.entrySet()) {
            SettingsService.InstanceAccountBinding binding =
                    SettingsCodec.decodeBinding(entry.getKey(), entry.getValue());
            if (binding != null) {
                bindings.add(binding);
            }
        }
        return List.copyOf(bindings);
    }

    int moveInstanceAccountBindings(Path fromDirectory, Path toDirectory,
                                    List<String> instances) throws IOException {
        if (fromDirectory == null || toDirectory == null
                || instances == null || instances.isEmpty()) {
            return 0;
        }
        Path from = fromDirectory.toAbsolutePath().normalize();
        Path to = toDirectory.toAbsolutePath().normalize();
        if (from.equals(to)) {
            return 0;
        }
        int[] moved = {0};
        store.update(properties -> {
            Map<String, String> states = SettingsCodec.parseInstanceAccounts(
                    properties.getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY));
            for (String instanceId : instances) {
                if (instanceId == null || instanceId.isBlank()) {
                    continue;
                }
                String accountId = states.get(SettingsCodec.instanceKey(from, instanceId));
                if (accountId == null || accountId.isBlank()) {
                    continue;
                }
                states.put(SettingsCodec.instanceKey(to, instanceId), accountId);
                moved[0]++;
            }
            if (!states.isEmpty()) {
                properties.setProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY,
                        SettingsCodec.instanceAccountsJson(states));
            }
        });
        return moved[0];
    }

    String clientToken() throws IOException {
        return store.compute(properties -> {
            String existing = properties.getProperty(SettingsSchema.CLIENT_TOKEN_KEY);
            if (existing != null && !existing.isBlank()) {
                return new SettingsStore.Computed<>(existing.trim(), false);
            }
            String created = UUID.randomUUID().toString().replace("-", "");
            properties.setProperty(SettingsSchema.CLIENT_TOKEN_KEY, created);
            return new SettingsStore.Computed<>(created, true);
        });
    }

    Optional<Path> authlibInjectorPath() throws IOException {
        return SettingsCodec.parsePath(
                store.load().getProperty(SettingsSchema.AUTHLIB_INJECTOR_KEY));
    }

    void setAuthlibInjectorPath(Path jar) throws IOException {
        store.update(properties -> {
            if (jar == null) {
                properties.remove(SettingsSchema.AUTHLIB_INJECTOR_KEY);
            } else {
                properties.setProperty(SettingsSchema.AUTHLIB_INJECTOR_KEY,
                        jar.toAbsolutePath().normalize().toString());
            }
        });
    }

    private static void writeInstanceAccounts(
            java.util.Properties properties, Map<String, String> states) {
        if (states.isEmpty()) {
            properties.remove(SettingsSchema.INSTANCE_ACCOUNTS_KEY);
        } else {
            properties.setProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY,
                    SettingsCodec.instanceAccountsJson(states));
        }
    }
}

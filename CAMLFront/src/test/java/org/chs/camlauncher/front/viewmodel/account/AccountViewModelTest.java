package org.chs.camlauncher.front.viewmodel.account;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountViewModelTest {
    @Test
    void validatesOfflineUsername() {
        assertEquals("account.error.usernameRequired",
                AccountViewModel.validateOfflineUsername("  "));
        assertNull(AccountViewModel.validateOfflineUsername("player"));
    }

    @Test
    void reportsFirstLoginValidationError() {
        AccountViewModel.LoginInput missingServer = AccountViewModel.validateLogin(
                null, "", "player", "secret");
        assertEquals("account.error.serverRequired", missingServer.errorKey());

        AccountViewModel.LoginInput missingUsername = AccountViewModel.validateLogin(
                "https://auth.example", "", "  ", "secret");
        assertEquals("account.error.usernameRequired", missingUsername.errorKey());

        AccountViewModel.LoginInput missingPassword = AccountViewModel.validateLogin(
                "https://auth.example", "", "player", "");
        assertEquals("account.error.passwordRequired", missingPassword.errorKey());
    }

    @Test
    void resolvesCustomServerAndReturnsNormalizedInput() {
        AccountViewModel.LoginInput input = AccountViewModel.validateLogin(
                AccountViewModel.CUSTOM_SERVER_ROOT,
                "  https://auth.example  ",
                " player ",
                "secret");

        assertNull(input.errorKey());
        assertEquals("https://auth.example", input.apiRoot());
        assertEquals("player", input.username());
        assertEquals("secret", input.password());
    }

    @Test
    void detectsPresetApiRoot() {
        List<String> presets = List.of("https://auth.example");
        assertTrue(AccountViewModel.isPresetApiRoot("https://auth.example", presets));
        assertFalse(AccountViewModel.isPresetApiRoot("https://other.example", presets));
    }
}

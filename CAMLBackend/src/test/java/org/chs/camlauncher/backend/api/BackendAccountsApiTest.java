package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.auth.AuthSession;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** 公开 facade 只能返回脱敏摘要，不能把内部 AuthSession 交给调用方。 */
class BackendAccountsApiTest {
    @Test
    void publicMethodsDoNotExposeAuthSession() {
        for (Method method : BackendAccounts.class.getMethods()) {
            assertFalse(method.toGenericString().contains(AuthSession.class.getName()),
                    () -> "公开 facade 不应暴露 AuthSession: " + method);
        }
    }
}

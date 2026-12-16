package org.chs.camlauncher.backend.auth;

/**
 * 账号是否具备可用凭据的统一状态。
 */
public enum AccountStatus {
    READY,
    NEEDS_LOGIN;

    public boolean needsLogin() {
        return this == NEEDS_LOGIN;
    }
}

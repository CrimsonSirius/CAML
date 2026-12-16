package org.chs.camlauncher.backend.auth;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;

/**
 * 认证相关错误码与异常的集中定义。
 *
 * <p>错误码字符串是语言资源和前端文案的稳定键，因此这里只集中管理、不改名；
 * 各认证服务通过同一入口构造异常，并统一 429、网络失败等分类。</p>
 */
public final class AuthError {
    public static final String ACCOUNT_MISSING = "auth.error.accountMissing";
    public static final String ACCOUNT_REQUIRED = "auth.error.accountRequired";
    public static final String INJECTOR_CHECKSUM = "auth.error.injectorChecksum";
    public static final String INJECTOR_NOT_FOUND = "auth.error.injectorNotFound";
    public static final String INVALID_CREDENTIALS = "auth.error.invalidCredentials";
    public static final String LOGIN_EXPIRED = "auth.error.loginExpired";
    public static final String LOGIN_REQUIRED = "auth.error.loginRequired";
    public static final String METADATA_UNAVAILABLE = "auth.error.metadataUnavailable";
    public static final String NO_ACCOUNT = "auth.error.noAccount";
    public static final String NO_SELECTED_PROFILE = "auth.error.noSelectedProfile";
    public static final String PASSWORD_REQUIRED = "auth.error.passwordRequired";
    public static final String PROFILE_MISSING = "auth.error.profileMissing";
    public static final String REQUEST_FAILED = "auth.error.requestFailed";
    public static final String RESPONSE_INVALID = "auth.error.responseInvalid";
    public static final String TOO_MANY_REQUESTS = "auth.error.tooManyRequests";
    public static final String USERNAME_REQUIRED = "auth.error.usernameRequired";

    public static final String MICROSOFT_ACCOUNT_SUSPENDED =
            "auth.microsoft.accountSuspended";
    public static final String MICROSOFT_CLIENT_ID_MISSING =
            "auth.microsoft.clientIdMissing";
    public static final String MICROSOFT_FORBIDDEN = "auth.microsoft.forbidden";
    public static final String MICROSOFT_LOGIN_DECLINED = "auth.microsoft.loginDeclined";
    public static final String MICROSOFT_LOGIN_EXPIRED = "auth.microsoft.loginExpired";
    public static final String MICROSOFT_LOGIN_FAILED = "auth.microsoft.loginFailed";
    public static final String MICROSOFT_LOGIN_TIMEOUT = "auth.microsoft.loginTimeout";
    public static final String MICROSOFT_MISSING_FIELD = "auth.microsoft.missingField";
    public static final String MICROSOFT_NO_LICENSE = "auth.microsoft.noLicense";
    public static final String MICROSOFT_NO_PROFILE = "auth.microsoft.noProfile";
    public static final String MICROSOFT_PROFILE_CHANGED = "auth.microsoft.profileChanged";
    public static final String MICROSOFT_REQUEST_FAILED = "auth.microsoft.requestFailed";
    public static final String MICROSOFT_RESPONSE_INVALID = "auth.microsoft.responseInvalid";
    public static final String MICROSOFT_SERVICE_UNAVAILABLE =
            "auth.microsoft.serviceUnavailable";
    public static final String MICROSOFT_TOO_MANY_REQUESTS = "auth.microsoft.tooManyRequests";
    public static final String MICROSOFT_WRONG_VERIFY_METHOD =
            "auth.microsoft.wrongVerifyMethod";
    public static final String MICROSOFT_XBOX_BANNED = "auth.microsoft.xboxBanned";
    public static final String MICROSOFT_XBOX_FAMILY = "auth.microsoft.xboxFamily";
    public static final String MICROSOFT_XBOX_NO_ACCOUNT = "auth.microsoft.xboxNoAccount";
    public static final String MICROSOFT_XBOX_REGION = "auth.microsoft.xboxRegion";
    public static final String MICROSOFT_XBOX_UNKNOWN = "auth.microsoft.xboxUnknown";

    /**
     * 与元数据、下载等共享的网络失败错误码。
     */
    public static final String NETWORK_REQUEST_FAILED = "network.requestFailed";

    private AuthError() {
    }

    public static BackendError of(String code, Object... args) {
        return BackendError.of(code, args);
    }

    public static BackendException exception(String code, Object... args) {
        return new BackendException(of(code, args));
    }

    public static BackendException exception(BackendError error, Throwable cause) {
        return new BackendException(error, cause);
    }

    public static boolean isCode(BackendException exception, String code) {
        return exception != null && exception.error() != null
                && code.equals(exception.error().code());
    }
}

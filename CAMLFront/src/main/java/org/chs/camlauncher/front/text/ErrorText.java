package org.chs.camlauncher.front.text;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendErrorCarrier;

/**
 * 错误码、崩溃 finding 和 Java advice 的统一文本格式化。
 */
public final class ErrorText {
    private ErrorText() {
    }

    public static String translate(BackendError error) {
        return error == null
                ? UiText.tr("error.unknown")
                : translateCode(error.code(), error.args().toArray());
    }

    public static String translateCode(String code, Object... args) {
        return code == null || code.isBlank()
                ? UiText.tr("error.unknown")
                : UiText.tr(code, args);
    }

    public static String translate(Throwable cause) {
        return translate(findBackendError(cause));
    }

    private static BackendError findBackendError(Throwable cause) {
        Throwable current = cause;
        while (current != null) {
            if (current instanceof BackendErrorCarrier carrier) {
                return carrier.error();
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
        }
        return null;
    }
}

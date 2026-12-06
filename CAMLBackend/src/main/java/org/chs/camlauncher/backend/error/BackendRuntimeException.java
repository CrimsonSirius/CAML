package org.chs.camlauncher.backend.error;

import java.util.Objects;

/**
 * 带稳定错误码的非受检异常，用于不能声明受检异常的构造/解析路径。
 */
public final class BackendRuntimeException extends RuntimeException implements BackendErrorCarrier {
    private final BackendError error;

    public BackendRuntimeException(BackendError error) {
        this(error, null);
    }

    public BackendRuntimeException(BackendError error, Throwable cause) {
        super(Objects.requireNonNull(error, "error").code(), cause);
        this.error = error;
    }

    @Override
    public BackendError error() {
        return error;
    }
}

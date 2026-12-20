package org.chs.camlauncher.front.text;

import org.chs.camlauncher.backend.language.contract.LanguageTextProvider;

import java.util.Objects;

/**
 * 测试用 UiText provider 作用域：安装受控 provider，关闭时恢复进入前的 provider。
 */
public final class UiTextTestProviderScope implements AutoCloseable {
    private final LanguageTextProvider previous;

    private UiTextTestProviderScope(LanguageTextProvider previous) {
        this.previous = previous;
    }

    public static UiTextTestProviderScope install(LanguageTextProvider provider) {
        Objects.requireNonNull(provider, "provider");
        return new UiTextTestProviderScope(UiText.replaceProvider(provider));
    }

    @Override
    public void close() {
        UiText.replaceProvider(previous);
    }
}

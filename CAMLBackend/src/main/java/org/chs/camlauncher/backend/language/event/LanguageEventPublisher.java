package org.chs.camlauncher.backend.language.event;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.language.contract.LanguageEvent;
import org.chs.camlauncher.backend.language.contract.LanguageEventListener;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 语言事件监听器注册与安全分发。
 */
public final class LanguageEventPublisher {
    private static final Logger LOGGER = LogManager.getLogger(LanguageEventPublisher.class);
    private final List<LanguageEventListener> listeners = new CopyOnWriteArrayList<>();

    public void add(LanguageEventListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void remove(LanguageEventListener listener) {
        listeners.remove(listener);
    }

    public void publish(LanguageEvent event) {
        for (LanguageEventListener listener : listeners) {
            try {
                listener.onLanguageEvent(event);
            } catch (RuntimeException e) {
                LOGGER.warn("语言事件监听器失败: {}", event, e);
            }
        }
    }
}

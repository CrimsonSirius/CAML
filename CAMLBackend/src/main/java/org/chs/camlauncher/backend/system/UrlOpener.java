package org.chs.camlauncher.backend.system;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * 使用系统浏览器打开 HTTP/HTTPS 链接，不依赖 JavaFX。
 */
public final class UrlOpener {
    private static final Logger LOGGER = LogManager.getLogger(UrlOpener.class);

    private UrlOpener() {
    }

    public static void open(String url) throws IOException {
        URI uri = validate(url);
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<String> command;
        if (osName.contains("win")) {
            command = List.of("rundll32.exe", "url.dll,FileProtocolHandler", uri.toString());
        } else if (osName.contains("mac")) {
            command = List.of("open", uri.toString());
        } else {
            command = List.of("xdg-open", uri.toString());
        }

        new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        LOGGER.info("已打开链接: {}", uri);
    }

    static URI validate(String url) throws IOException {
        if (url == null || url.isBlank()) {
            throw new IOException("链接不能为空");
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new IOException("链接格式无效: " + url, e);
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || uri.getHost() == null
                || uri.getHost().isBlank()) {
            throw new IOException("只允许打开 HTTP/HTTPS 链接: " + url);
        }
        return uri;
    }
}
